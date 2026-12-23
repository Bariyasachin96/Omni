
#include <jni.h>
#include <string>
#include <cmath>
#include <cstring>
#include <cstdio>
#include <vector>
#include <unordered_map>
#include <unordered_set>
#include <stdint.h>
#include <mutex>
#include <memory>
#include <algorithm>
#include <limits>
#include <iterator>
#include <atomic>
#include "compact_lang_det.h"
#include "unicode_tables.h"   // generated from the Unicode Character Database
#include "smart_number_keywords.h"   // the keyword cache keyed on the hint list (J-48)
#include "encodings.h"
#include "compact_lang_det_impl.h"
// the tables read in at load (JNI_OnLoad); the harness slicer drops this line
#include "image_warm.h"
// java.lang.String, looked up ONCE. Android's JNI tips: "cache the IDs in
// JNI_OnLoad" -- FindClass is a class-loader lookup, and nativeGetLanguages
// ran it on every call. Held as a global ref, because a local one dies with the
// call. A function taking JNIEnv* rather than a bare global, so the desktop
// harnesses' slicer (which drops anything that takes a JNIEnv*) drops it too.
// The first caller fills it; JNI_OnLoad is that caller on a device.
static jclass stringClassRef(JNIEnv* env) {
    static std::mutex lock;
    static jclass cached = nullptr;
    std::lock_guard<std::mutex> guard(lock);
    if (!cached) {
        jclass local = env->FindClass("java/lang/String");
        if (!local) return nullptr;                 // exception pending
        cached = static_cast<jclass>(env->NewGlobalRef(local));
        env->DeleteLocalRef(local);
    }
    return cached;
}
// The entry points, bound once at load (owner, 2026-10-07): ART otherwise
// looks each Java_* symbol up with dlsym the first time it is called. Defined
// at the end of this file; registerNatives below is too.
static void registerNatives(JNIEnv* env);
JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    // The detector's tables, read in now rather than on the first word: see
    // image_warm.h. Any address inside this library names it.
    evwarm::startAdvisingOwnImage(reinterpret_cast<const void*>(&JNI_OnLoad));
    JNIEnv* env = nullptr;
    if (vm && vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK && env) {
        if (!stringClassRef(env)) env->ExceptionClear();
        registerNatives(env);
    }
    return JNI_VERSION_1_6;
}

// ==========================================================================
//  UTF-8 AND UTF-16 PRIMITIVES
//  Decoding, encoding, and the UTF-16 length helpers that exist so the 24- and
//  48-character context windows count the same units Java counts.
// ==========================================================================
inline int utf8ToCodepoint(const unsigned char* utf8, int& len) {
    if (utf8[0] < 0x80)               { len=1; return utf8[0]; }
    if ((utf8[0]&0xE0)==0xC0)         { len=2; return ((utf8[0]&0x1F)<<6)|(utf8[1]&0x3F); }
    if ((utf8[0]&0xF0)==0xE0)         { len=3; return ((utf8[0]&0x0F)<<12)|((utf8[1]&0x3F)<<6)|(utf8[2]&0x3F); }
    if ((utf8[0]&0xF8)==0xF0)         { len=4; return ((utf8[0]&0x07)<<18)|((utf8[1]&0x3F)<<12)|((utf8[2]&0x3F)<<6)|(utf8[3]&0x3F); }
    len=1; return utf8[0];
}
// ---------------------------------------------------------------------------
// AutoTTS 5.7.7.26 clsCLD2.a(int) / clsCLD2.b(String): decorated Latin letters
// are folded back to plain ASCII before any language detection runs. Without
// this a whole sentence written in maths-bold or script Unicode -- which is
// ordinary on social media -- comes back UNKNOWN and falls through to the
// preferred language.
//
// normalizeFancyCodepoint is a mechanical transcription of a(int). It was
// verified rather than eyeballed: a(int) was extracted, compiled with javac,
// swept over all 1,114,112 code points, and the 1,062 mappings it produces were
// diffed against the same sweep of this function. Identical.

// ==========================================================================
//  UNICODE NORMALISER          AutoTTS clsCLD2.a(int) / clsCLD2.b(String)
//  PROVEN: tools/verify/normalizer/run.sh -- 1,062 mappings over every code
//  point. If this is ever touched, re-run that. Do not hand-check it.
// ==========================================================================
static int normalizeFancyCodepoint(int n3) {
        if (n3 >= 119808 && n3 <= 120483) {
            if ((n3 = (n3 - 119808) % 52) >= 26) return n3 + 71;
            return n3 + 65;
        }
        if (n3 == 120484) {
            return 105;
        }
        if (n3 == 120485) {
            return 106;
        }
        if (n3 >= 120782 && n3 <= 120831) {
            return (n3 - 120782) % 10 + 48;
        }
        if (n3 >= 65296 && n3 <= 65305) {
            return n3 - 65248;
        }
        if (n3 >= 65313 && n3 <= 65338) {
            return n3 - 65248;
        }
        if (n3 >= 65345 && n3 <= 65370) {
            return n3 - 65248;
        }
        if (n3 == 8450) return 67;
        if (n3 == 8469) return 78;
        if (n3 == 8484 || n3 == 8488) return 90;
        if (n3 == 8492) return 66;
        if (n3 == 8493) return 67;
        if (n3 == 8499) return 77;
        if (n3 == 8500) return 111;
        switch (n3) {
            default: {
                switch (n3) {
                    default: {
                        switch (n3) {
                            default: {
                                switch (n3) {
                                    default: {
                                        if (n3 >= 9398 && n3 <= 9423) {
                                            return n3 - 9333;
                                        }
                                        if (n3 >= 9424 && n3 <= 9449) {
                                            return n3 - 9327;
                                        }
                                        if (n3 == 9450) {
                                            return 48;
                                        }
                                        if (n3 >= 9312 && n3 <= 9320) {
                                            return n3 - 9263;
                                        }
                                        if (n3 >= 9372 && n3 <= 9397) {
                                            return n3 - 9275;
                                        }
                                        if (n3 >= 127312 && n3 <= 127337) {
                                            return n3 - 127247;
                                        }
                                        if (n3 >= 127344 && n3 <= 127369) {
                                            return n3 - 127279;
                                        }
                                        if (n3 >= 127280 && n3 <= 127305) {
                                            return n3 - 127215;
                                        }
                                        switch (n3) {
                                            default: {
                                                if (n3 == 688) return 104;
                                                if (n3 == 7491) return 97;
                                                if (n3 == 7501) return 103;
                                                if (n3 == 7506) return 111;
                                                if (n3 == 7515) return 118;
                                                if (n3 == 7580) return 99;
                                                if (n3 == 7584) return 102;
                                                if (n3 == 7611) return 122;
                                                if (n3 == 8305) return 105;
                                                if (n3 == 8319) return 110;
                                                if (n3 == 690) return 106;
                                                if (n3 == 691) return 114;
                                                if (n3 == 695) return 119;
                                                if (n3 == 696) return 121;
                                                if (n3 == 7503) return 107;
                                                if (n3 == 7504) return 109;
                                                switch (n3) {
                                                    default: {
                                                        switch (n3) {
                                                            default: {
                                                                switch (n3) {
                                                                    default: {
                                                                        if (n3 == 8304) {
                                                                            return 48;
                                                                        }
                                                                        if (n3 == 185) {
                                                                            return 49;
                                                                        }
                                                                        if (n3 == 178) {
                                                                            return 50;
                                                                        }
                                                                        if (n3 == 179) {
                                                                            return 51;
                                                                        }
                                                                        if (n3 >= 8308 && n3 <= 8313) {
                                                                            return n3 - 8256;
                                                                        }
                                                                        if (n3 >= 8320 && n3 <= 8329) {
                                                                            return n3 - 8272;
                                                                        }
                                                                        switch (n3) {
                                                                            default: {
                                                                                return n3;
                                                                            }
                                                                            case 8348: {
                                                                                return 116;
                                                                            }
                                                                            case 8347: {
                                                                                return 115;
                                                                            }
                                                                            case 8346: {
                                                                                return 112;
                                                                            }
                                                                            case 8345: {
                                                                                return 110;
                                                                            }
                                                                            case 8344: {
                                                                                return 109;
                                                                            }
                                                                            case 8343: {
                                                                                return 108;
                                                                            }
                                                                            case 8342: {
                                                                                return 107;
                                                                            }
                                                                            case 8341: {
                                                                                return 104;
                                                                            }
                                                                            case 8339: {
                                                                                return 120;
                                                                            }
                                                                            case 8338: {
                                                                                return 111;
                                                                            }
                                                                            case 8337: {
                                                                                return 101;
                                                                            }
                                                                            case 8336: 
                                                                                break;
                                                                        }
                                                                        return 97;
                                                                    }
                                                                    case 7512: {
                                                                        return 117;
                                                                    }
                                                                    case 7511: {
                                                                        return 116;
                                                                    }
                                                                    case 7510: 
                                                                        break;
                                                                }
                                                                return 112;
                                                            }
                                                            case 7497: {
                                                                return 101;
                                                            }
                                                            case 7496: {
                                                                return 100;
                                                            }
                                                            case 7495: 
                                                                break;
                                                        }
                                                        return 98;
                                                    }
                                                    case 739: {
                                                        return 120;
                                                    }
                                                    case 738: {
                                                        return 115;
                                                    }
                                                    case 737: 
                                                        break;
                                                }
                                                return 108;
                                            }
                                            case 42801: {
                                                return 83;
                                            }
                                            case 42800: {
                                                return 70;
                                            }
                                            case 7458: {
                                                return 90;
                                            }
                                            case 7457: {
                                                return 87;
                                            }
                                            case 7456: {
                                                return 86;
                                            }
                                            case 7452: {
                                                return 85;
                                            }
                                            case 7451: {
                                                return 84;
                                            }
                                            case 7448: {
                                                return 80;
                                            }
                                            case 7439: {
                                                return 79;
                                            }
                                            case 7437: {
                                                return 77;
                                            }
                                            case 7435: {
                                                return 75;
                                            }
                                            case 7434: {
                                                return 74;
                                            }
                                            case 7431: {
                                                return 69;
                                            }
                                            case 7429: {
                                                return 68;
                                            }
                                            case 7428: {
                                                return 67;
                                            }
                                            case 7424: {
                                                return 65;
                                            }
                                            case 671: {
                                                return 76;
                                            }
                                            case 668: {
                                                return 72;
                                            }
                                            case 665: {
                                                return 66;
                                            }
                                            case 655: {
                                                return 89;
                                            }
                                            case 640: {
                                                return 82;
                                            }
                                            case 628: {
                                                return 78;
                                            }
                                            case 618: {
                                                return 73;
                                            }
                                            case 610: 
                                                break;
                                        }
                                        return 71;
                                    }
                                    case 8497: {
                                        return 70;
                                    }
                                    case 8496: {
                                        return 69;
                                    }
                                    case 8495: 
                                        break;
                                }
                                return 101;
                            }
                            case 8475: 
                            case 8476: 
                            case 8477: {
                                return 82;
                            }
                            case 8474: {
                                return 81;
                            }
                            case 8473: 
                                break;
                        }
                        return 80;
                    }
                    case 8467: {
                        return 108;
                    }
                    case 8466: {
                        return 76;
                    }
                    case 8464: 
                    case 8465: 
                        break;
                }
                return 73;
            }
            case 8462: {
                return 104;
            }
            case 8459: 
            case 8460: 
            case 8461: {
                return 72;
            }
            case 8458: 
                break;
        }
        return 103;
    }

static void appendCodepointUtf8(std::string& out, int cp){
    if(cp < 0x80){ out += (char)cp; }
    else if(cp < 0x800){ out += (char)(0xC0|(cp>>6)); out += (char)(0x80|(cp&0x3F)); }
    else if(cp < 0x10000){ out += (char)(0xE0|(cp>>12)); out += (char)(0x80|((cp>>6)&0x3F)); out += (char)(0x80|(cp&0x3F)); }
    else { out += (char)(0xF0|(cp>>18)); out += (char)(0x80|((cp>>12)&0x3F)); out += (char)(0x80|((cp>>6)&0x3F)); out += (char)(0x80|(cp&0x3F)); }
}

// clsCLD2.b's scan, moved from UTF-16 chars to code points. b() tests
// n3 == 55349 and n3 == 55356, which are the lead surrogates 0xD835 and 0xD83C,
// so on code points those become the first two ranges here. Trail surrogates
// are 0xDC00-0xDFFF and match none of the others, so the two forms agree.
static bool isFancyTrigger(int cp){
    return (cp >= 0x1D400 && cp <= 0x1D7FF)      // 55349, maths alphanumerics
        || (cp >= 0x1F000 && cp <= 0x1F3FF)      // 55356, squared / regional
        || (cp >= 0x2102  && cp <= 0x2134)       // 8450..8500
        || (cp >= 0xFF10  && cp <= 0xFF5A)       // 65296..65370
        || (cp >= 0x2460  && cp <= 0x24EA)       // 9312..9450
        || (cp >= 0x1D00  && cp <= 0x1DBB)       // 7424..7611
        || (cp >= 0x262   && cp <= 0x2E3)        // 610..739
        || (cp >= 0x2070  && cp <= 0x209C)       // 8304..8348
        || cp == 0xB9 || cp == 0xB2 || cp == 0xB3          // 185, 178, 179
        || cp == 0xA730 || cp == 0xA731;                   // 42800, 42801
}

// clsCLD2.a's fold first; where it leaves a code point alone, the styling
// compatibility forms of the current Unicode (kUniFold: font, circled, wide,
// super/subscript, squared, small, narrow forms of one ASCII letter or digit --
// e.g. the outlined digits U+1CCF0.., the modifier capitals U+1D2C..) fold to
// that letter too (owner, 2026-10-06: "latest Unicode"). Every target is ASCII,
// which neither table touches, so folding twice still changes nothing.
static int foldCodepoint(int cp){
    int folded = normalizeFancyCodepoint(cp);
    if(folded != cp) return folded;
    return uniValue(kUniFold, cp, cp);
}

// Does the text hold anything the fold would change? Split out (owner,
// 2026-10-01) so a caller can keep its own string when the answer is no,
// instead of getting a copy of it back from normalizeFancyText.
static bool needsFancyFold(const std::string& text){
    for(int at = 0; at < (int)text.size(); ){
        int cpLen = 0;
        int cp = utf8ToCodepoint((const unsigned char*)text.data() + at, cpLen);
        if(cpLen <= 0) cpLen = 1;
        if(isFancyTrigger(cp) || uniValue(kUniFold, cp, -1) >= 0) return true;
        at += cpLen;
    }
    return false;
}
static std::string normalizeFancyText(const std::string& text){
    // The fast path matters: b() returns the ORIGINAL string when there is
    // nothing to fold, so ordinary text is never rebuilt.
    if(!needsFancyFold(text)) return text;
    std::string out;
    out.reserve(text.size());
    for(int at = 0; at < (int)text.size(); ){
        int cpLen = 0;
        int cp = utf8ToCodepoint((const unsigned char*)text.data() + at, cpLen);
        if(cpLen <= 0) cpLen = 1;
        appendCodepointUtf8(out, foldCodepoint(cp));
        at += cpLen;
    }
    return out;
}
// ---------------------------------------------------------------------------

// ==========================================================================
//  EMOJI
// ==========================================================================
// Extended_Pictographic + Emoji_Component of the current Unicode (kUniEmoji,
// generated), minus # * 0-9 and ZWJ (owner, 2026-10-06). This was a hand list
// from Unicode 11-era data: it missed every emoji since (🟠 U+1F7E0, 🫠 U+1FAE0,
// the 1FA70-1FAFF block ...) and the tag characters, so a tag flag was cut in two.
inline bool isEmoji(int codePoint) {
    return uniIn(kUniEmoji, codePoint);
}
// libcld2 getLanguageSpans' script of one code point (languageSpansFlat's classifyScript).
static int spanScriptSlot(int codePoint){
    // 0x653ae8: `and w8, w8, #0x5f / sub w8, w8, #0x5b / cmn w8, #0x1a /
    // b.lo 0x653b88`. b.lo is taken when the folded byte is OUTSIDE
    // [0x41, 0x5A], and 0x653b88 is `mov w27, w3` -- keep the current
    // script. A letter falls through to 0x653b78, `mov w27, #1` = Latin.
    // So a letter means Latin and anything else means "no information",
    // exactly like the ASCII fast path in the caller. This branch is
    // reachable only through an OVERLONG UTF-8 sequence, which is not
    // hypothetical: JNI hands out modified UTF-8, where U+0000 is C0 80.
    if (codePoint < 0x80) {
        int folded = codePoint & 0x5F;
        return (folded >= 0x41 && folded <= 0x5A) ? 1 : -1;
    }
    // Everything above ASCII from the current Unicode (kUniSpanSlot,
    // generated; owner 2026-10-06). libcld2's hand-made block test stopped at
    // Unicode ~6: CJK Extensions G-J, Cyrillic Extended-C/D, Arabic
    // Extended-B/C, Georgian Mtavruli, Myanmar Extended-A/B, Ethiopic
    // Extended ... all read as "no script". A code point takes its Script's
    // slot; a Common/Inherited one the single slot its Script_Extensions
    // name, else none -- which is why the danda (U+0964/5, a dozen Indic
    // scripts) stays neutral exactly as 5.7.7.26 made it by hand.
    return uniValue(kUniSpanSlot, codePoint, -1);
}

// ==========================================================================
//  SHARED STATE AND FORWARD DECLARATIONS
// ==========================================================================
// No "kind" any more (owner, 2026-10-01): a second pass over every chunk used
// to work out whether it was all number / punctuation / emoji, and nothing read
// the answer -- the Kotlin branches on the TYPE d0.t resolved (parts[0]) and
// never on parts[1]. The field stays in each record as "0" so the record
// layout does not change.
struct ChunkResult { std::string lang; std::string text; int type; };
// The two sets are held as IMMUTABLE shared snapshots (owner, 2026-10-01):
// detectWindowed used to COPY both hash sets under the mutex on every call --
// every utterance in auto and Google mode. Now setDetectSets swaps in new
// pointers and a reader takes two refcounted pointers; nobody ever changes a
// set in place, so a snapshot read outside the mutex is exactly the copy it
// used to make.
typedef std::shared_ptr<const std::unordered_set<std::string>> LangSetPtr;
static std::mutex detectSetMutex;
static LangSetPtr detectOkIso3Set = std::make_shared<const std::unordered_set<std::string>>();
static LangSetPtr enabledLangSet = std::make_shared<const std::unordered_set<std::string>>();
// activeSmartNumberKeywords calls this 1,288 lines before it is defined.
static std::string currentLanguageHints();

// ==========================================================================
//  SMART NUMBER READING        AutoTTS d0.i / d0.a / d0.e / d0.p / d0.m / d0.r / d0.s
//  The keyword table is cached for the life of the process and never rebuilt,
//  exactly as AutoTTS caches it in d0.j. That is deliberate; see INVARIANTS.
// ==========================================================================
static const char* const smartNumberKeywords[][20] = {
    {"*", "otp", "pin", "sms", "imei", "cvv", "tel", "fax", "hotline", "sim", "whatsapp", "zalo", "viber", "telegram", nullptr},
    {"en", "phone", "mobile", "cell", "call", "dial", "code", "extension", "ext", "passcode", "verification", "account", "contact", nullptr},
    {"vi", "điện thoại", "sđt", "gọi", "di động", "mã", "liên hệ", "tổng đài", "tài khoản", "cccd", "cmnd", nullptr},
    {"hi", "फ़ोन", "फोन", "मोबाइल", "कॉल", "कोड", "खाता", "संपर्क", "डायल", nullptr},
    {"ur", "فون", "موبائل", "کال", "نمبر", "کوڈ", "رابطہ", "اکاؤنٹ", nullptr},
    {"fa", "تلفن", "موبایل", "تماس", "شماره", "کد", "همراه", "حساب", nullptr},
    {"ar", "هاتف", "جوال", "اتصل", "اتصال", "رقم", "رمز", "كود", "حساب", "موبايل", nullptr},
    {"ru", "телефон", "моб", "мобильный", "звони", "позвони", "код", "номер", "счёт", "счет", "добавочный", nullptr},
    {"uk", "телефон", "моб", "дзвони", "зателефонуй", "код", "номер", "рахунок", nullptr},
    {"de", "telefon", "handy", "anruf", "anrufen", "durchwahl", "code", "konto", "mobil", "rufnummer", "vorwahl", nullptr},
    {"fr", "téléphone", "tél", "portable", "appel", "appelez", "code", "poste", "compte", "mobile", "numéro", nullptr},
    {"es", "teléfono", "móvil", "celular", "llama", "llamar", "código", "cuenta", "extensión", "número", nullptr},
    {"pt", "telefone", "celular", "telemóvel", "ligar", "ligue", "código", "conta", "ramal", "número", nullptr},
    {"it", "telefono", "cellulare", "chiama", "chiamare", "codice", "conto", "interno", "numero", nullptr},
    {"tr", "telefon", "cep", "ara", "arayın", "kod", "dahili", "hesap", "numara", nullptr},
    {"in", "telepon", "ponsel", "hp", "hubungi", "kode", "rekening", "nomor", "seluler", nullptr},
    {"id", "telepon", "ponsel", "hp", "hubungi", "kode", "rekening", "nomor", "seluler", nullptr},
    {"ms", "telefon", "bimbit", "hubungi", "kod", "akaun", "nombor", "talian", nullptr},
    {"jv", "telpon", "telpun", "nomer", "kode", "hubungi", nullptr},
    {"th", "โทรศัพท์", "โทร", "มือถือ", "รหัส", "เบอร์", "บัญชี", "ติดต่อ", "สายด่วน", nullptr},
    {"pl", "telefon", "komórka", "zadzwoń", "kod", "numer", "konto", "wewnętrzny", nullptr},
    {"ne", "फोन", "मोबाइल", "कल", "नम्बर", "कोड", "खाता", "सम्पर्क", nullptr},
    {"af", "telefoon", "foon", "selfoon", "skakel", "kode", "rekening", "nommer", nullptr},
    {"ja", "電話", "携帯", "コード", "番号", "内線", "口座", "連絡", "ダイヤル", nullptr},
    {"ko", "전화", "휴대폰", "핸드폰", "코드", "번호", "내선", "계좌", "연락", "문자", nullptr},
    {"zh", "电话", "電話", "手机", "手機", "号码", "號碼", "代码", "代碼", "验证码", "驗證碼", "分机", "分機", "账号", "帳號", "拨打", "撥打", "热线", "熱線", nullptr},
    {"nl", "telefoon", "bel", "bellen", "code", "mobiel", "nummer", "rekening", "toestel", nullptr},
    {"sv", "telefon", "ring", "mobil", "kod", "nummer", "konto", "anknytning", nullptr},
    {"da", "telefon", "ring", "mobil", "kode", "nummer", "konto", nullptr},
    {"no", "telefon", "ring", "mobil", "kode", "nummer", "konto", nullptr},
    {"fi", "puhelin", "soita", "kännykkä", "koodi", "numero", "tili", nullptr},
    {"cs", "telefon", "zavolej", "mobil", "kód", "číslo", "účet", "linka", nullptr},
    {"sk", "telefón", "zavolaj", "mobil", "kód", "číslo", "účet", "linka", nullptr},
    {"hu", "telefon", "hívj", "mobil", "kód", "szám", "számla", "mellék", nullptr},
    {"ro", "telefon", "sună", "mobil", "cod", "număr", "cont", "interior", nullptr},
    {"bg", "телефон", "обади", "мобилен", "код", "номер", "сметка", nullptr},
    {"el", "τηλέφωνο", "τηλ", "κινητό", "κωδικός", "αριθμός", "λογαριασμός", nullptr},
    {"iw", "טלפון", "נייד", "חייג", "קוד", "מספר", "חשבון", "שלוחה", nullptr},
    {"he", "טלפון", "נייד", "חייג", "קוד", "מספר", "חשבון", "שלוחה", nullptr},
    {"bn", "ফোন", "মোবাইল", "কল", "নম্বর", "কোড", "হিসাব", "যোগাযোগ", nullptr},
    {"ta", "தொலைபேசி", "கைபேசி", "அழை", "எண்", "குறியீடு", "கணக்கு", nullptr},
    {"te", "ఫోన్", "మొబైల్", "కాల్", "నంబర్", "కోడ్", "ఖాతా", nullptr},
    {"kn", "ಫೋನ್", "ಮೊಬೈಲ್", "ಕರೆ", "ಸಂಖ್ಯೆ", "ಕೋಡ್", "ಖಾತೆ", nullptr},
    {"ml", "ഫോൺ", "മൊബൈൽ", "വിളിക്കുക", "നമ്പർ", "കോഡ്", "അക്കൗണ്ട്", nullptr},
    {"mr", "फोन", "मोबाईल", "कॉल", "क्रमांक", "कोड", "खाते", "संपर्क", nullptr},
    {"gu", "ફોન", "મોબાઇલ", "કૉલ", "નંબર", "કોડ", "ખાતું", nullptr},
    {"pa", "ਫੋਨ", "ਮੋਬਾਈਲ", "ਕਾਲ", "ਨੰਬਰ", "ਕੋਡ", "ਖਾਤਾ", nullptr},
    {"si", "දුරකථන", "ජංගම", "අමතන්න", "අංකය", "කේතය", "ගිණුම", nullptr},
    {"km", "ទូរស័ព្ទ", "លេខ", "កូដ", "ទំនាក់ទំនង", "គណនី", nullptr},
    {"my", "ဖုန်း", "မိုဘိုင်း", "နံပါတ်", "ကုဒ်", "အကောင့်", "ဆက်သွယ်", nullptr},
    {"lo", "ໂທລະສັບ", "ເບີ", "ລະຫັດ", "ບັນຊີ", "ຕິດຕໍ່", nullptr},
    {"sw", "simu", "piga", "namba", "nambari", "msimbo", "akaunti", nullptr},
    {"tl", "telepono", "tawag", "tumawag", "numero", nullptr},
};
static const int smartNumberKeywordRows = 53;
// THE KEYWORD LIST FOR THE ENABLED LANGUAGES, CACHED ON THE LIST IT WAS BUILT
// FROM (J-48, 2026-12-23). This used to be a bool and a vector - built once,
// never rebuilt, on the claim that "the answer never changes once built". The
// answer is derived from the enabled-language hints, and setLanguageHints exists
// to change exactly those, so a language enabled after the first number had been
// read contributed no keywords until the process restarted: a phone number in it
// was grouped as ordinary digits instead of being re-spaced.
//
// The cache now keys on the hint string it was built from, so any caller that
// sees a different list gets a rebuilt one whether or not someone remembered to
// invalidate, and every caller holds an immutable snapshot, so a rebuild cannot
// pull the list out from under a loop that is iterating it. The contract is run
// by tools/verify/smartnumber/run.sh against this shape AND against the old one,
// which it must fail - that is what makes the harness a test of the defect.
static SmartNumberKeywordCache smartNumberKeywordsForHints;
static SmartNumberKeywordCache::List buildSmartNumberKeywords(const std::string& hints){
    std::unordered_set<std::string> enabled;
    size_t from = 0;
    while(from <= hints.size()){
        size_t at = hints.find(',', from);
        std::string one = hints.substr(from, at == std::string::npos ? std::string::npos : at - from);
        if(!one.empty()) enabled.insert(one);
        if(at == std::string::npos) break;
        from = at + 1;
    }
    std::vector<std::string> collected;
    for(int row = 0; row < smartNumberKeywordRows; row++){
        std::string tag = smartNumberKeywords[row][0];
        if(tag != "*" && enabled.find(tag) == enabled.end()) continue;
        for(int col = 1; smartNumberKeywords[row][col]; col++) collected.push_back(smartNumberKeywords[row][col]);
    }
    return collected;
}
// The hint list is read OUTSIDE the cache's lock - currentLanguageHints takes its
// own - which is why the build runs outside it too, and why no lock is ever taken
// while holding another.
static SmartNumberKeywordCache::Snapshot activeSmartNumberKeywords(){
    return smartNumberKeywordsForHints.get(currentLanguageHints(), buildSmartNumberKeywords);
}
// Java's Character.isLetter (d0.p asks it): General_Category Lu/Ll/Lt/Lm/Lo
// of the current Unicode (kUniLetter, generated; owner 2026-10-06). The old
// block list called IPA, Latin Extended-E, most scripts after Unicode 5 and
// whole blocks of unassigned code points the wrong thing.
static bool isLetterCodepoint(int codePoint){
    if(codePoint < 0x80) return (codePoint>=0x41&&codePoint<=0x5A)||(codePoint>=0x61&&codePoint<=0x7A);
    return uniIn(kUniLetter, codePoint);
}
// ---------------------------------------------------------------------------
// FROM THE UNICODE DATA, NOT TYPED BY HAND (owner, 2026-10-07: "jo old hai vahan
// per sab kuchh update kar do"). Each one reads a table tools/unicode/gen_tables.py
// writes from UCD 18; tools/verify/unicode2/run.sh checks them against Java.
//
// A decimal digit is General_Category Nd -- Java's Character.isDigit: ASCII 0-9
// and the Devanagari, Gujarati, Bengali, Arabic-Indic, Thai... digits alike.
// AutoTTS's d0 used the regex [0-9], so a "१२३" was read as letters of the
// script around it; it is a number now, in every mode (a DEPARTURE).
static int decimalDigitValue(int cp){
    if(cp >= '0' && cp <= '9') return cp - '0';
    if(cp < 0x80) return -1;
    size_t a = 0, b = sizeof(kUniDigit) / sizeof(kUniDigit[0]);
    while(a < b){
        size_t m = (a + b) / 2;
        if((uint32_t)cp < kUniDigit[m].lo) b = m;
        else if((uint32_t)cp > kUniDigit[m].hi) a = m + 1;
        else return kUniDigit[m].v + (cp - (int)kUniDigit[m].lo);
    }
    return -1;
}
static inline bool isDecimalDigit(int cp){ return decimalDigitValue(cp) >= 0; }
// A currency symbol: AutoTTS's Currency Symbols block (U+20A0-20CF) plus every
// General_Category Sc outside ASCII (the cent, pound, yen, rial... signs). '$'
// is named on its own where it is meant.
static inline bool isCurrencySymbol(int cp){ return (cp >= 0x20A0 && cp <= 0x20CF) || uniIn(kUniCurrency, cp); }
// Java's Character.isWhitespace (Zs Zl Zp minus the no-break spaces, plus the
// controls Java names). One function now; it was typed out twice.
static inline bool isJavaWhitespace(int cp){ return uniIn(kUniJavaSpace, cp); }
// Reads one code point at `at`; *digit gets its value or -1.
static inline int digitAt(const std::string& text, size_t at, int& cpLen){
    return decimalDigitValue(utf8ToCodepoint((const unsigned char*)text.c_str() + at, cpLen));
}
static bool keywordMatchesAnywhere(const std::string& keyword){
    int cpLen = 0;
    int firstCp = utf8ToCodepoint((const unsigned char*)keyword.c_str(), cpLen);
    // AutoTTS d0.p's blocks first (unchanged), then every letter of a script
    // written without spaces, from Line_Break (CJK Ext B-J, Tai Tham, Tai Viet...).
    if(uniIn(kUniNoSpace, firstCp)) return true;
    if(firstCp>=0x0E00 && firstCp<=0x0EFF) return true;
    if(firstCp>=0x1000 && firstCp<=0x109F) return true;
    if(firstCp>=0x1780 && firstCp<=0x17FF) return true;
    if(firstCp>=0x2E80 && firstCp<=0x9FFF) return true;
    if(firstCp>=0xAC00 && firstCp<=0xD7AF) return true;
    if(firstCp>=0xF900 && firstCp<=0xFAFF) return true;
    return false;
}
static int codepointBefore(const std::string& text, size_t at){
    if(at == 0) return -1;
    size_t back = at - 1;
    while(back > 0 && ((unsigned char)text[back] & 0xC0) == 0x80) back--;
    int cpLen = 0;
    return utf8ToCodepoint((const unsigned char*)text.c_str() + back, cpLen);
}
static bool contextHasKeyword(const std::string& text, const std::vector<std::string>& keywords){
    if(text.empty()) return false;
    for(const std::string& keyword : keywords){
        size_t at = text.find(keyword);
        if(at == std::string::npos) continue;
        // Decided by the keyword's first code point alone, so once per keyword.
        if(keywordMatchesAnywhere(keyword)) return true;
        while(at != std::string::npos){
            int before = codepointBefore(text, at);
            bool openBefore = (before < 0) || !isLetterCodepoint(before);
            size_t after = at + keyword.size();
            bool openAfter = true;
            if(after < text.size()){
                int cpLen = 0;
                openAfter = !isLetterCodepoint(utf8ToCodepoint((const unsigned char*)text.c_str() + after, cpLen));
            }
            if(openBefore && openAfter) return true;
            at = text.find(keyword, at + 1);
        }
    }
    return false;
}
// String.toLowerCase(Locale.ROOT), which is what AutoTTS's d0 calls: the simple
// Lowercase_Mapping of every code point, SpecialCasing's one unconditional
// mapping (U+0130 -> i + U+0307), and Final_Sigma (a capital sigma that ends a
// word lowers to the final form). It covered Latin-1, Greek and Cyrillic by hand.
static_assert(EV_SPECIAL_LOWER_COUNT == 1, "SpecialCasing gained an unconditional lowercase mapping -- add it here");
static std::string lowerCaseRoot(const std::string& text){
    std::vector<int> cps;
    cps.reserve(text.size());
    size_t at = 0;
    while(at < text.size()){
        int cpLen = 0;
        cps.push_back(utf8ToCodepoint((const unsigned char*)text.c_str() + at, cpLen));
        at += cpLen;
    }
    std::string out;
    out.reserve(text.size() + 4);
    for(size_t k = 0; k < cps.size(); k++){
        int cp = cps[k];
        if(cp == 0x130){ out += 'i'; appendCodepointUtf8(out, 0x307); continue; }
        if(cp == 0x3A3){
            // Final_Sigma: a cased letter before (skipping case-ignorables), and
            // no cased letter after (skipping case-ignorables).
            bool before = false;
            for(size_t b = k; b > 0; b--){
                int c = cps[b - 1];
                if(uniIn(kUniCaseIgnorable, c)) continue;
                before = uniIn(kUniCased, c); break;
            }
            bool after = false;
            for(size_t f = k + 1; f < cps.size(); f++){
                int c = cps[f];
                if(uniIn(kUniCaseIgnorable, c)) continue;
                after = uniIn(kUniCased, c); break;
            }
            appendCodepointUtf8(out, (before && !after) ? 0x3C2 : 0x3C3);
            continue;
        }
        int lowered = cp;
        if(cp >= 'A' && cp <= 'Z') lowered = cp + 0x20;
        else if(cp >= 0x80) lowered = cp + uniValue(kUniLowerDelta, cp, 0);
        appendCodepointUtf8(out, lowered);
    }
    return out;
}
static bool hasEnoughDigits(const std::string& text){
    int digits = 0;
    size_t at = 0;
    while(at < text.size()){
        int cpLen = 0;
        int codePoint = utf8ToCodepoint((const unsigned char*)text.c_str() + at, cpLen);
        if(isDecimalDigit(codePoint)) digits++;
        else if(codePoint==',' || codePoint=='.' || codePoint==':' || codePoint=='%' || codePoint=='$') return false;
        else if(isCurrencySymbol(codePoint)) return false;
        at += cpLen;
    }
    return digits >= 4;
}
// AutoTTS 5.7.7.26 c3.d0.b, used with Matcher.matches():
//     Pattern.compile("[0-9]{1,2}:[0-9]{2}(:[0-9]{2})?")
// matches() means the WHOLE string, and the pattern is compiled with no flags
// -- unlike every other pattern in that class, which pass 64 (UNICODE_CASE) --
// so [0-9] is ASCII digits only.
//
// Written as a scan rather than a regex, and the greedy-with-backtracking case
// is why the leading run is counted rather than capped at two: for "123:45" the
// regex tries "12" then "1" for [0-9]{1,2}, fails to find ':' either way, and
// rejects. Counting all leading digits and requiring 1 or 2 rejects it too.
static bool looksLikeClockTime(const std::string& text){
    size_t at = 0;
    int cpLen = 0;
    auto digitsFrom = [&](size_t& pos){ size_t n = 0; while(pos < text.size() && digitAt(text, pos, cpLen) >= 0){ pos += cpLen; n++; } return n; };
    size_t digits = digitsFrom(at);
    if(digits < 1 || digits > 2) return false;
    if(at >= text.size() || text[at] != ':') return false;
    at++;
    if(digitsFrom(at) != 2) return false;
    if(at == text.size()) return true;
    if(text[at] != ':') return false;
    at++;
    return digitsFrom(at) == 2 && at == text.size();
}
static bool isPhoneShaped(const std::string& raw){
    size_t begin = 0, finish = raw.size();
    while(begin < finish && (unsigned char)raw[begin] <= 0x20) begin++;
    while(finish > begin && (unsigned char)raw[finish-1] <= 0x20) finish--;
    std::string text = raw.substr(begin, finish - begin);
    if(text.empty()) return false;
    // Straight after the empty check, exactly where 5.7.7.26 puts it.
    if(looksLikeClockTime(text)) return false;
    int digits = 0, run = 0, longestRun = 0;
    bool sawComma = false, sawDot = false, sawCurrency = false;
    size_t at = 0;
    while(at < text.size()){
        int cpLen = 0;
        int codePoint = utf8ToCodepoint((const unsigned char*)text.c_str() + at, cpLen);
        if(isDecimalDigit(codePoint)){ digits++; run++; if(run>longestRun) longestRun = run; }
        else if(codePoint==','){ run = 0; sawComma = true; }
        else if(codePoint=='.'){ run = 0; sawDot = true; }
        else if(codePoint=='%' || codePoint=='$' || isCurrencySymbol(codePoint)){ run = 0; sawCurrency = true; }
        else run = 0;
        at += cpLen;
    }
    if(digits == 0) return false;
    if(sawCurrency) return false;
    if((text.rfind("+", 0) == 0 || text.rfind("00", 0) == 0) && digits >= 8) return true;
    std::string body = text;
    if(body[0] == '+' || body[0] == '-') body = body.substr(1);
    { int firstLen = 0; if(!body.empty() && digitAt(body, 0, firstLen) == 0 && digits >= 5) return true; }
    if(!sawComma && !sawDot){
        if(longestRun >= 7) return true;
        std::vector<std::string> parts;
        std::string current;
        for(char ch : body){
            if(ch==' ' || ch=='\t' || ch=='\n' || ch=='\r' || ch=='-'){ if(!current.empty()){ parts.push_back(current); current.clear(); } }
            else current += ch;
        }
        if(!current.empty()) parts.push_back(current);
        if((int)parts.size() >= 3 && digits >= 7){
            bool grouped = true;
            for(const std::string& part : parts){
                size_t partCps = 0;
                for(size_t p = 0; p < part.size(); ){ int len = 0; utf8ToCodepoint((const unsigned char*)part.c_str() + p, len); p += len; partCps++; }
                if(partCps < 2 || partCps > 4){ grouped = false; break; }
                for(size_t p = 0; p < part.size(); ){ int len = 0; if(digitAt(part, p, len) < 0){ grouped = false; break; } p += len; }
                if(!grouped) break;
            }
            if(grouped) return true;
        }
    }
    return false;
}
// Code point by code point: a digit run is any decimal digits (Nd), so a
// Devanagari or Gujarati number is grouped like an ASCII one.
static std::string respaceDigits(const std::string& text, int groupSize){
    int size = groupSize > 1 ? groupSize : 1;      // Math.max(1, AutoTtsService.f0)
    std::string out;
    out.reserve(text.size() * 2);
    int run = 0;
    size_t at = 0;
    while(at < text.size()){
        int cpLen = 0;
        if(digitAt(text, at, cpLen) >= 0){
            if(run > 0 && run % size == 0) out += ' ';
            run++;
        } else {
            run = 0;
        }
        out.append(text, at, cpLen);
        at += cpLen;
    }
    return out;
}
// ==========================================================================
//  CODE-POINT PREDICATES
//  Note two pairs that look mergeable and are not: cpIsAsciiPunct EXCLUDES
//  backslash while isLatinPunctuation includes it, and cpIsJavaSpace and
//  isJavaWhitespace both read kUniJavaSpace now (one table, two names).
// ==========================================================================
static bool cpIsNumericCore(int codePoint){
    return isDecimalDigit(codePoint) || codePoint == 0x00B0 || codePoint == 0x00D7 ||
           codePoint == 0x00F7 || isCurrencySymbol(codePoint);
}
static bool cpIsAsciiPunct(int codePoint){
    return (codePoint >= 0x21 && codePoint <= 0x2F) || (codePoint >= 0x3A && codePoint <= 0x40) ||
           codePoint == 0x5B || (codePoint >= 0x5D && codePoint <= 0x60) || (codePoint >= 0x7B && codePoint <= 0x7E);
}
static bool cpIsPosixPunct(int codePoint){ return cpIsAsciiPunct(codePoint) || codePoint == 0x5C; }
static bool cpIsGeneralPunct(int codePoint){ return codePoint >= 0x2000 && codePoint <= 0x206F; }
static bool cpIsPosixSpace(int codePoint){
    return codePoint == 0x20 || (codePoint >= 0x09 && codePoint <= 0x0D);
}
static bool cpIsPunctRun(int codePoint){
    return cpIsGeneralPunct(codePoint) || cpIsAsciiPunct(codePoint) || cpIsPosixSpace(codePoint);
}
static bool cpIsJavaSpace(int codePoint){ return isJavaWhitespace(codePoint); }
static bool cpIsEmojiRunChar(int codePoint){ return isEmoji(codePoint) || codePoint == 0x200D; }
// The caller has usually decoded the code point at `offset` already; this
// takes it rather than decoding it again (owner, 2026-10-01).
static int emojiRunLengthFrom(const std::string& text, int offset, int codePoint, int cpLen){
    int len = (int)text.size();
    if(codePoint == 0x23 || codePoint == 0x2A || (codePoint >= 0x30 && codePoint <= 0x39)){
        int at = offset + cpLen;
        if(at < len){
            int nextLen = 0;
            int nextCp = utf8ToCodepoint((const unsigned char*)text.c_str() + at, nextLen);
            if(nextCp == 0xFE0F){ at += nextLen; if(at >= len) return 0; nextCp = utf8ToCodepoint((const unsigned char*)text.c_str() + at, nextLen); }
            if(nextCp == 0x20E3) return at + nextLen - offset;
        }
        return 0;
    }
    if(cpIsEmojiRunChar(codePoint)) return cpLen;
    return 0;
}
static int emojiRunLengthAt(const std::string& text, int offset){
    if(offset >= (int)text.size()) return 0;
    int cpLen = 0;
    int codePoint = utf8ToCodepoint((const unsigned char*)text.c_str() + offset, cpLen);
    return emojiRunLengthFrom(text, offset, codePoint, cpLen);
}
static bool cpIsLetterOrDigitForNumberEdge(int codePoint){
    return isDecimalDigit(codePoint) || isLetterCodepoint(codePoint);
}
static int codepointAtOffset(const std::string& text, int offset, int& cpLen){
    return utf8ToCodepoint((const unsigned char*)text.c_str() + offset, cpLen);
}
static int codepointBeforeOffset(const std::string& text, int offset){
    if(offset <= 0) return -1;
    int back = offset - 1;
    while(back > 0 && ((unsigned char)text[back] & 0xC0) == 0x80) back--;
    int cpLen = 0;
    return codepointAtOffset(text, back, cpLen);
}
static int utf16LengthOf(const std::string& text){
    int units = 0, at = 0, len = (int)text.size();
    while(at < len){
        int cpLen = 0;
        int codePoint = utf8ToCodepoint((const unsigned char*)text.c_str() + at, cpLen);
        units += (codePoint >= 0x10000) ? 2 : 1;
        at += cpLen;
    }
    return units;
}
static std::string lastUtf16Units(const std::string& text, int want){
    int at = (int)text.size(), units = 0;
    while(at > 0 && units < want){
        int back = at - 1;
        while(back > 0 && ((unsigned char)text[back] & 0xC0) == 0x80) back--;
        int cpLen = 0;
        int codePoint = utf8ToCodepoint((const unsigned char*)text.c_str() + back, cpLen);
        int cost = (codePoint >= 0x10000) ? 2 : 1;
        if(units + cost > want) break;
        units += cost;
        at = back;
    }
    return text.substr(at);
}
static std::string firstUtf16Units(const std::string& text, int want){
    int at = 0, units = 0, len = (int)text.size();
    while(at < len && units < want){
        int cpLen = 0;
        int codePoint = utf8ToCodepoint((const unsigned char*)text.c_str() + at, cpLen);
        int cost = (codePoint >= 0x10000) ? 2 : 1;
        if(units + cost > want) break;
        units += cost;
        at += cpLen;
    }
    return text.substr(0, at);
}

// ==========================================================================
//  SEGMENT TYPING AND SPLITTING    AutoTTS d0.j / d0.b / d0.c / d0.d
//  Types are 0 whitespace, 1 Latin, 2 non-Latin, 3 number, 4 punctuation,
//  5 emoji -- and the type is what ultimately picks the voice.
// ==========================================================================
static int segmentTypeOf(const std::string& text){
    bool allSpace = true, allPunct = true, allNumber = true, allEmoji = true, sawDigit = false, sawAny = false;
    int at = 0, len = (int)text.size();
    while(at < len){
        int cpLen = 0;
        int codePoint = codepointAtOffset(text, at, cpLen);
        sawAny = true;
        if(!cpIsJavaSpace(codePoint)) allSpace = false;
        if(!cpIsPunctRun(codePoint)) allPunct = false;
        if(isDecimalDigit(codePoint)) sawDigit = true;
        else if(!(cpIsNumericCore(codePoint) || cpIsGeneralPunct(codePoint) || cpIsPosixPunct(codePoint) || cpIsPosixSpace(codePoint))) allNumber = false;
        if(allEmoji){
            int emojiLen = emojiRunLengthFrom(text, at, codePoint, cpLen);
            if(emojiLen <= 0) allEmoji = false;
            else if(emojiLen > cpLen){ at += emojiLen; continue; }
        }
        at += cpLen;
    }
    if(!sawAny) return 1;
    if(allSpace) return 0;
    if(allPunct) return 4;
    if(allNumber && sawDigit) return 3;
    if(allEmoji) return 5;
    return 1;
}
struct TextSegment { std::string text; int type; std::string lang; };
static void splitByPunct(const std::string& text, std::vector<TextSegment>& out){
    int at = 0, len = (int)text.size(), prev = 0;
    while(at < len){
        int cpLen = 0;
        int codePoint = codepointAtOffset(text, at, cpLen);
        if(!cpIsPunctRun(codePoint)){ at += cpLen; continue; }
        int runStart = at;
        // Every code point of the run passes cpIsPunctRun, so segmentTypeOf
        // would answer 0 if all are Java whitespace and 4 otherwise: worked out
        // here instead of reading the run again (owner, 2026-10-01).
        bool runAllSpace = true;
        while(at < len){
            int nextLen = 0;
            int nextCp = codepointAtOffset(text, at, nextLen);
            if(!cpIsPunctRun(nextCp)) break;
            if(!cpIsJavaSpace(nextCp)) runAllSpace = false;
            at += nextLen;
        }
        if(runStart != prev){
            std::string piece = text.substr(prev, runStart - prev);
            int pieceType = segmentTypeOf(piece);
            out.push_back({std::move(piece), pieceType, ""});
        }
        std::string run = text.substr(runStart, at - runStart);
        int runType = runAllSpace ? 0 : 4;
        out.push_back({std::move(run), runType, ""});
        prev = at;
    }
    if(prev < len){
        std::string piece = text.substr(prev);
        int pieceType = segmentTypeOf(piece);
        out.push_back({std::move(piece), pieceType, ""});
    }
}
static bool matchNumberRun(const std::string& text, int start, int& matchEnd){
    int len = (int)text.size();
    int before = codepointBeforeOffset(text, start);
    if(before >= 0 && cpIsLetterOrDigitForNumberEdge(before)) return false;
    int at = start, cpLen = 0;
    int codePoint = codepointAtOffset(text, at, cpLen);
    if(codePoint == '+' || codePoint == '-'){
        at += cpLen;
        if(at >= len) return false;
        codePoint = codepointAtOffset(text, at, cpLen);
    }
    if(!cpIsNumericCore(codePoint)) return false;
    at += cpLen;
    int coreEnd = at, bestEnd = -1, scan = at;
    while(scan < len){
        int scanLen = 0;
        int scanCp = codepointAtOffset(text, scan, scanLen);
        if(!(cpIsNumericCore(scanCp) || cpIsPosixSpace(scanCp) || cpIsAsciiPunct(scanCp))) break;
        scan += scanLen;
        if(cpIsNumericCore(scanCp)) bestEnd = scan;
    }
    int end = bestEnd > 0 ? bestEnd : coreEnd;
    if(end < len){
        int afterLen = 0;
        int afterCp = codepointAtOffset(text, end, afterLen);
        if(cpIsLetterOrDigitForNumberEdge(afterCp)) return false;
    }
    matchEnd = end;
    return true;
}
static void splitByNumber(const std::string& text, std::vector<TextSegment>& out){
    int at = 0, len = (int)text.size(), prev = 0;
    while(at < len){
        int matchEnd = 0;
        if(matchNumberRun(text, at, matchEnd)){
            if(at != prev) splitByPunct(text.substr(prev, at - prev), out);
            out.push_back({text.substr(at, matchEnd - at), 3, ""});
            prev = at = matchEnd;
            continue;
        }
        int cpLen = 0;
        codepointAtOffset(text, at, cpLen);
        at += cpLen;
    }
    if(prev < len) splitByPunct(text.substr(prev), out);
}
static void splitByEmoji(const std::string& text, std::vector<TextSegment>& out){
    int at = 0, len = (int)text.size(), prev = 0;
    while(at < len){
        int cpLen = 0;
        int codePoint = codepointAtOffset(text, at, cpLen);
        int startLen = emojiRunLengthFrom(text, at, codePoint, cpLen);
        if(startLen <= 0){ at += cpLen; continue; }
        int runStart = at;
        while(at < len){
            int nextLen = emojiRunLengthAt(text, at);
            if(nextLen <= 0) break;
            at += nextLen;
        }
        if(runStart != prev) out.push_back({text.substr(prev, runStart - prev), 2, ""});
        out.push_back({text.substr(runStart, at - runStart), 5, ""});
        prev = at;
    }
    if(prev < len) out.push_back({text.substr(prev), 2, ""});
}
// A number segment that is nothing but clock times (owner, 2026-11-04: "timing
// jo hai vah English mein hi hona chahie"): "10:23", "22:05:41", and a pair or
// range of them ("10:00 - 18:00", "1:23 / 4:56"). Each time is the shape above,
// [0-9]{1,2}:[0-9]{2}(:[0-9]{2})?, in ASCII digits; between two times only
// spaces and ASCII punctuation other than ':'. The edges are trimmed because a
// number segment carries the whitespace the first merge gave it ("10:23 ").
// A number segment holds ASCII digits only: native digits are non-Latin text
// and never reach splitByNumber (a time in them arrives already rewritten in
// ASCII digits, nativeClockLengthAt), and fullwidth ones are folded before it.
static bool isClockTimeText(const std::string& text){
    size_t at = 0, end = text.size();
    while(at < end && (unsigned char)text[at] <= 0x20) at++;
    while(end > at && (unsigned char)text[end-1] <= 0x20) end--;
    if(at == end) return false;
    auto asciiDigits = [&](size_t& pos){ size_t n = 0; while(pos < end && text[pos] >= '0' && text[pos] <= '9'){ pos++; n++; } return n; };
    while(true){
        size_t hour = asciiDigits(at);
        if(hour < 1 || hour > 2 || at >= end || text[at] != ':') return false;
        at++;
        if(asciiDigits(at) != 2) return false;
        if(at < end && text[at] == ':'){ at++; if(asciiDigits(at) != 2) return false; }
        if(at == end) return true;
        size_t separatorFrom = at;
        while(at < end && !(text[at] >= '0' && text[at] <= '9')){
            unsigned char c = (unsigned char)text[at];
            if(c == ':' || !(cpIsPosixSpace(c) || cpIsAsciiPunct(c))) return false;
            at++;
        }
        if(at == separatorFrom || at == end) return false;
    }
}
// A clock time in a script's OWN digits (owner, 2026-11-04: "sirf Hindi ke liye
// mat fix karna ... sabhi language ke sath fix ho jaaye"). CLDR 48.2's
// defaultNumberingSystem gives Marathi and Nepali Devanagari digits, Bengali and
// Assamese Bengali ones, Urdu (India) and Persian Extended Arabic-Indic, Burmese
// Myanmar, so a phone in one of those languages writes a message's time as
// "१०:२३" -- text of that script, never a number segment, so it went to that
// script's voice whatever the number mode said. From `at` (a digit that is not
// ASCII), the length in bytes of one time of isClockTimeText's shape, or 0: not
// after a letter or a digit (matchNumberRun's edge) and not followed by one, and
// neither after nor before ':' (no piece of a longer colon chain is a time). The
// caller writes it in ASCII digits, which every Latin voice reads.
static int nativeClockLengthAt(const std::string& text, int at){
    int before = codepointBeforeOffset(text, at);
    if(before >= 0 && (before == ':' || cpIsLetterOrDigitForNumberEdge(before))) return 0;
    int pos = at, len = (int)text.size();
    auto digits = [&](){ int n = 0, cpLen = 0; while(pos < len && digitAt(text, (size_t)pos, cpLen) >= 0){ pos += cpLen; n++; } return n; };
    int hour = digits();
    if(hour < 1 || hour > 2 || pos >= len || text[pos] != ':') return 0;
    pos++;
    if(digits() != 2) return 0;
    if(pos < len && text[pos] == ':'){ pos++; if(digits() != 2) return 0; }
    if(pos < len){
        int cpLen = 0;
        int after = codepointAtOffset(text, pos, cpLen);
        if(after == ':' || cpIsLetterOrDigitForNumberEdge(after)) return 0;
    }
    return pos - at;
}
static std::string asciiDigitsOf(const std::string& text){
    std::string out;
    out.reserve(text.size());
    size_t at = 0;
    while(at < text.size()){
        int cpLen = 0;
        int value = digitAt(text, at, cpLen);
        if(value >= 0) out += (char)('0' + value);
        else out.append(text, at, (size_t)cpLen);
        at += (size_t)cpLen;
    }
    return out;
}
struct ReadingModes {
    int numberMode = 0; std::string numberSpecific;
    int punctuationMode = 0; std::string punctuationSpecific;
    int emojiMode = 0; std::string emojiSpecific;
    bool punctuationInFlow = true;
    bool smartNumber = false;
    int smartNumberGroupSize = 1;                  // AutoTtsService.f0
};

// ==========================================================================
//  THE SEGMENTER               AutoTTS c3.d0.t
//  The heart of the app: one utterance in, typed chunks out.
//  PROVEN: tools/verify/segmenter/run.sh -- 163,296 cases against AutoTTS.
// ==========================================================================
// ==========================================================================
// c3.w's Latin pattern -- Basic Latin to Latin Extended-B, Latin Extended
// Additional, General Punctuation, Currency Symbols, Latin Extended-C/D -- and,
// added to it, every Script=Latin code point of the current Unicode (kUniLatin;
// owner 2026-10-06): IPA, Latin Extended-E/F/G, the Latin modifier letters and
// the fullwidth Latin letters are Latin text too. Only ADDS to the old pattern.
static bool isLatinBufferCp(int codePoint){
    return (codePoint <= 0x024F) ||
           (codePoint >= 0x1E00 && codePoint <= 0x1EFF) ||
           (codePoint >= 0x2000 && codePoint <= 0x206F) ||
           (codePoint >= 0x20A0 && codePoint <= 0x20CF) ||
           (codePoint >= 0x2C60 && codePoint <= 0x2C7F) ||
           (codePoint >= 0xA720 && codePoint <= 0xA7FF) ||
           uniIn(kUniLatin, codePoint);
}
static std::vector<ChunkResult> buildMixChunks(const std::vector<std::string>& sentences, const std::string& latinFallback, const std::string& nonLatinFallback, const ReadingModes& modes, const std::string& neutralDefault, int neutralType, bool disableAdvancedDetection, bool isDual = false) {
    std::vector<ChunkResult> result;
    std::string fullText;
    for (auto& sentence : sentences) { if (!sentence.empty()) { fullText += sentence; fullText += ' '; } }
    if (fullText.empty()) return result;
    {
        {
            size_t textBegin = 0, textEnd = fullText.size();
            while (textBegin < textEnd && (unsigned char)fullText[textBegin] <= 0x20) ++textBegin;
            while (textEnd > textBegin && (unsigned char)fullText[textEnd - 1] <= 0x20) --textEnd;
            if (textBegin == textEnd) return result;
            fullText = fullText.substr(textBegin, textEnd - textBegin);
        }
        auto isUnicodeWs = [](int codePoint) -> bool {
            return (codePoint >= 0x09 && codePoint <= 0x0D) || codePoint == 0x20 ||
                   codePoint == 0x00A0 || codePoint == 0x2007 || codePoint == 0x202F || codePoint == 0xFEFF;
        };
        // A run of non-space code points is copied in ONE append when it ends
        // (owner, 2026-10-01); the bytes are the ones the per-code-point
        // append copied, in the same order.
        std::string collapsed; collapsed.reserve(fullText.size());
        bool prevWs = false;
        int collapsePos = 0, collapseLen = (int)fullText.size(), keepFrom = -1;
        while (collapsePos < collapseLen) {
            int cpLen = 0;
            int codePoint = utf8ToCodepoint((const unsigned char*)&fullText[collapsePos], cpLen);
            if (cpLen <= 0) cpLen = 1;
            if (isUnicodeWs(codePoint)) {
                if (keepFrom >= 0) { collapsed.append(fullText, (size_t)keepFrom, (size_t)(collapsePos - keepFrom)); keepFrom = -1; }
                if (!prevWs) collapsed += ' ';
                prevWs = true;
            } else {
                if (keepFrom < 0) keepFrom = collapsePos;
                prevWs = false;
            }
            collapsePos += cpLen;
        }
        if (keepFrom >= 0) collapsed.append(fullText, (size_t)keepFrom, (size_t)(collapseLen - keepFrom));
        fullText = std::move(collapsed);
    }
    // c3.d0.t: d0.q(clsCLD2.b(text.replaceAll(...).replaceAll(...))). The
    // whitespace collapse above is the two replaceAll calls, the bidi strip
    // below is q(), and this is clsCLD2.b sitting between them.
    if (needsFancyFold(fullText)) fullText = normalizeFancyText(fullText);
    if (fullText.empty()) return result;
    {
        // The bidi controls are cut out and everything between them is copied
        // in ONE append per stretch (owner, 2026-10-01). Most texts carry
        // none, and then nothing is copied at all.
        std::string clean;
        bool cut = false;
        int bytePos = 0, byteLen = (int)fullText.size(), keepFrom = 0;
        while (bytePos < byteLen) {
            int cpLen = 0;
            int codePoint = utf8ToCodepoint((const unsigned char*)&fullText[bytePos], cpLen);
            // Bidi_Control of the current Unicode (kUniBidiControl): the
            // marks and embeddings d0.q strips, plus the isolates U+2066-2069
            // (Unicode 6.3) it predates (owner, 2026-10-06).
            if (uniIn(kUniBidiControl, codePoint)) {
                if (!cut) { clean.reserve(fullText.size()); cut = true; }
                clean.append(fullText, (size_t)keepFrom, (size_t)(bytePos - keepFrom));
                bytePos += cpLen;
                keepFrom = bytePos;
                continue;
            }
            bytePos += cpLen;
        }
        if (cut) {
            if (keepFrom < byteLen) clean.append(fullText, (size_t)keepFrom, (size_t)(byteLen - keepFrom));
            fullText = std::move(clean);
        }
    }
    if (fullText.empty()) return result;
    // A CLOCK TIME THAT ENDS A TEXT IS READ WITH THE LATIN TEXT (owner,
    // 2026-11-04: "WhatsApp per ... 10:23 ... Hindi text chal raha hai to timing
    // bhi Hindi mein hi bol deta hai ... timing jo hai vah English mein hi hona
    // chahie", then "bich wala ... jaise tha pahle ... sirf last mein"). "Auto
    // language" gives a number the type of the nearest text before it, so a
    // message's time after a Hindi post ("नमस्ते, 10:23 am") joined the Hindi chunk
    // and the Hindi voice read it. Under Auto a time that ENDS a text -- text
    // before it, and after it, past numbers, punctuation and emoji, nothing or
    // text of the other kind ("am", "Read") -- is now a word of the Latin
    // (primary) text: the Latin preferred voice in mix mode, English in dual.
    // It is that in originalTypes too, so punctuation or an emoji after it
    // follows it. A time with the same kind of text on both sides ("कल 10:30
    // बजे"), a time with no text before it, every other number, and the
    // Primary / Secondary / Specific choices are exactly as before.
    //
    // A time in a script's own digits ("१०:२३", nativeClockLengthAt) is text of
    // that script, never a number segment, so it is cut out of the text around
    // it as a number segment in ASCII digits -- but only when it then ends a
    // text. The segments are worked out with every such time cut out; one that
    // does not end a text is put back and they are worked out again, until each
    // time still cut out ends one. Without any, this is one pass.
    std::vector<TextSegment> segs;
    std::vector<int> endingClocks;                 // segments the rule makes Latin text
    std::vector<int> nativeClocksToCut;            // start offsets, sorted, once narrowed
    bool cutEveryNativeClock = (modes.numberMode == 0);
    while (true) {
        segs.clear();
        segs.reserve(fullText.size() / 8 + 4);
        std::vector<int> nativeAt;                 // per segment: the native time cut out there, or -1
        int nativeCut = 0;
        {
            // The Latin / non-Latin buffer is always one contiguous stretch of
            // fullText, so it is cut out once when it ends instead of being built
            // a code point at a time (owner, 2026-10-01).
            int bufStart = 0, bufKind = -1;
            auto flushBuf = [&](int bufEnd) {
                if (bufKind == -1 || bufEnd <= bufStart) return;
                std::string buf = fullText.substr((size_t)bufStart, (size_t)(bufEnd - bufStart));
                if (bufKind == 1) splitByEmoji(buf, segs);
                else splitByNumber(buf, segs);
            };
            int len = (int)fullText.size(), i = 0;
            while (i < len) {
                int cpLen = 0;
                int codePoint = utf8ToCodepoint((const unsigned char*)&fullText[i], cpLen);
                // A time in a script's own digits is cut out of the text around it
                // as a number segment written in ASCII digits, under "Auto language"
                // only. The text before it is flushed as it is, and the text after
                // it starts a buffer of its own.
                if (modes.numberMode == 0 && codePoint >= 0x80 && isDecimalDigit(codePoint) &&
                    (cutEveryNativeClock || std::binary_search(nativeClocksToCut.begin(), nativeClocksToCut.end(), i))) {
                    int clockLen = nativeClockLengthAt(fullText, i);
                    if (clockLen > 0) {
                        flushBuf(i);
                        nativeAt.resize(segs.size(), -1);
                        segs.push_back({asciiDigitsOf(fullText.substr((size_t)i, (size_t)clockLen)), 3, ""});
                        nativeAt.push_back(i);
                        nativeCut++;
                        i += clockLen;
                        bufStart = i;
                        bufKind = -1;
                        continue;
                    }
                }
                bool latRange = isLatinBufferCp(codePoint);
                int kind = latRange ? 0 : 1;
                if (bufKind != -1 && bufKind != kind) { flushBuf(i); bufStart = i; }
                bufKind = kind;
                i += cpLen;
            }
            flushBuf(len);
            if (nativeCut > 0) nativeAt.resize(segs.size(), -1);
        }
        std::vector<std::vector<int>> nativeIn;    // per merged segment: the native times it holds
        {
            std::vector<TextSegment> mergedSegs;
            mergedSegs.reserve(segs.size());
            int segIdx = 0, segCount = (int)segs.size();
            while (segIdx < segCount) {
                std::string runText = std::move(segs[segIdx].text);
                int runType = segs[segIdx].type;
                int runEnd = segIdx + 1;
                while (runEnd < segCount && segs[runEnd].type != -1 &&
                       (segs[runEnd].type == runType || segs[runEnd].type == 0)) {
                    runText += segs[runEnd].text;
                    runEnd++;
                }
                if (nativeCut > 0) {
                    nativeIn.emplace_back();
                    for (int pieceIdx = segIdx; pieceIdx < runEnd; pieceIdx++)
                        if (nativeAt[pieceIdx] >= 0) nativeIn.back().push_back(nativeAt[pieceIdx]);
                }
                mergedSegs.push_back({std::move(runText), runType, ""});
                segIdx = runEnd;
            }
            segs = std::move(mergedSegs);
        }
        if (segs.empty()) return result;
        if (modes.smartNumber) {
            // The snapshot is held for the whole loop: a rebuild on another
            // thread replaces the cache's pointer, never this list (J-48).
            const SmartNumberKeywordCache::Snapshot keywordsSnapshot = activeSmartNumberKeywords();
            const std::vector<std::string>& keywords = *keywordsSnapshot;
            for (int segPos = 0; segPos < (int)segs.size(); segPos++) {
                if (segs[segPos].type != 3) continue;
                const std::string& numberText = segs[segPos].text;
                bool respace = isPhoneShaped(numberText);
                if (!respace && !keywords.empty() && hasEnoughDigits(numberText)) {
                    // Every segment is whole code points, so the UTF-16 length of
                    // the joined context is the sum of the pieces' lengths: each
                    // piece is measured once and the context joined once, instead
                    // of re-measuring (and front-inserting into) the growing
                    // string on every step (owner, 2026-10-01).
                    int beforeUnits = 0, firstBack = segPos;
                    while (firstBack > 0 && beforeUnits < 48) { firstBack--; beforeUnits += utf16LengthOf(segs[firstBack].text); }
                    std::string before;
                    for (int backIdx = firstBack; backIdx < segPos; backIdx++) before += segs[backIdx].text;
                    if (beforeUnits > 48) before = lastUtf16Units(before, 48);
                    int afterUnits = 0, nextIdx = segPos + 1;
                    std::string after;
                    for (; nextIdx < (int)segs.size() && afterUnits < 24; nextIdx++) {
                        after += segs[nextIdx].text;
                        afterUnits += utf16LengthOf(segs[nextIdx].text);
                    }
                    if (afterUnits > 24) after = firstUtf16Units(after, 24);
                    respace = contextHasKeyword(lowerCaseRoot(before), keywords) ||
                              contextHasKeyword(lowerCaseRoot(after), keywords);
                }
                if (respace) segs[segPos].text = respaceDigits(numberText, modes.smartNumberGroupSize);
            }
        }
        // Which clock times end a text: the nearest text type before (1 or 2; none,
        // or the leading whitespace run, is no text) and after, skipping numbers,
        // punctuation and emoji as c3.d0.k's scans do. All are decided before any
        // is changed, so one time's answer never depends on another's.
        endingClocks.clear();
        if (modes.numberMode == 0) {
            int segCount = (int)segs.size();
            for (int clockIdx = 0; clockIdx < segCount; clockIdx++) {
                if (segs[clockIdx].type != 3 || !isClockTimeText(segs[clockIdx].text)) continue;
                int textBefore = 0, textAfter = 0;
                for (int scan = clockIdx - 1; scan >= 0; scan--) {
                    int type = segs[scan].type;
                    if (type != 3 && type != 4 && type != 5) { textBefore = type; break; }
                }
                if (textBefore != 1 && textBefore != 2) continue;
                for (int scan = clockIdx + 1; scan < segCount; scan++) {
                    int type = segs[scan].type;
                    if (type != 3 && type != 4 && type != 5) { textAfter = type; break; }
                }
                if (textAfter != textBefore) endingClocks.push_back(clockIdx);
            }
        }
        if (nativeCut == 0) break;
        std::vector<int> stillCut;
        for (int clockIdx : endingClocks) stillCut.insert(stillCut.end(), nativeIn[clockIdx].begin(), nativeIn[clockIdx].end());
        if ((int)stillCut.size() == nativeCut) break;
        std::sort(stillCut.begin(), stillCut.end());
        nativeClocksToCut = std::move(stillCut);
        cutEveryNativeClock = false;
    }
    (void)disableAdvancedDetection;
    for (int clockIdx : endingClocks) segs[clockIdx].type = 1;
    std::vector<int> originalTypes;
    originalTypes.reserve(segs.size());
    for (auto& seg : segs) originalTypes.push_back(seg.type);
    auto isTypedRun = [](int type) { return type != 3 && type != 4 && type != 5; };
    // c3.d0.i(nArray, n3): the nearest type at or before n3-1 that is not 3, 4
    // or 5 -- and it RETURNS that type even when it is 0, rather than reading
    // past it. Type 0 is all-whitespace and survives the first merge only at
    // index 0, which happens when the text began with U+00A0, U+2007, U+202F or
    // U+FEFF: trim() strips nothing above U+0020, so the leading character is
    // still there when the whitespace collapse turns it into a space.
    auto typeBefore = [&](int segPos) {
        for (int prevIdx = segPos - 1; prevIdx >= 0; prevIdx--) {
            int type = originalTypes[prevIdx];
            if (type != 3 && type != 4 && type != 5) return type;
        }
        return 0;
    };
    // c3.d0.h(nArray): the same scan, forwards from the start of the array.
    auto typeAnywhere = [&]() {
        for (int scanIdx = 0; scanIdx < (int)originalTypes.size(); scanIdx++) {
            int type = originalTypes[scanIdx];
            if (type != 3 && type != 4 && type != 5) return type;
        }
        return 0;
    };
    // c3.d0.k(nArray, n3, n7): backwards, then forwards, then the neutral type.
    // A 0 from either scan counts as "not found", so a whitespace neighbour
    // sends the segment to the neutral type instead of to the next real run.
    auto surroundingType = [&](int segPos) {
        int found = typeBefore(segPos);
        if (found == 0) found = typeAnywhere();
        if (found == 0) return neutralType;
        return found;
    };
    for (int segPos = 0; segPos < (int)segs.size(); segPos++) {
        int segType = originalTypes[segPos];
        if (isTypedRun(segType)) continue;
        int typeMode = (segType == 3) ? modes.numberMode
                     : (segType == 4) ? modes.punctuationMode : modes.emojiMode;
        if (typeMode == 3) continue;
        segs[segPos].type = (typeMode == 0) ? surroundingType(segPos) : typeMode;
    }
    for (auto& seg : segs) {
        seg.lang = (seg.type == 1) ? latinFallback
                 : (seg.type == 2) ? nonLatinFallback
                 : (seg.type == 3) ? modes.numberSpecific
                 : (seg.type == 4) ? modes.punctuationSpecific
                 : (seg.type == 5) ? modes.emojiSpecific : neutralDefault;
    }
    bool punctuationApart = (modes.punctuationMode != 0 && !modes.punctuationInFlow);
    int mergePos = 0, segTotal = (int)segs.size();
    result.reserve(segs.size());
    while (mergePos < segTotal) {
        std::string runText = std::move(segs[mergePos].text);
        int runType = segs[mergePos].type;
        std::string runLang = segs[mergePos].lang.empty() ? latinFallback : segs[mergePos].lang;
        if (punctuationApart && originalTypes[mergePos] == 4) {
            result.push_back({std::move(runLang), std::move(runText), runType});
            mergePos++;
            continue;
        }
        mergePos++;
        while (mergePos < segTotal && segs[mergePos].type == runType &&
               !(punctuationApart && originalTypes[mergePos] == 4)) {
            runText += segs[mergePos].text;
            mergePos++;
        }
        result.push_back({std::move(runLang), std::move(runText), runType});
    }
    return result;
}

// ==========================================================================
//  READING A jstring, THE ONE WAY (2026-09-10)
//
//  GetStringUTFChars ALLOCATES, and it answers nullptr when it cannot -- with
//  an OutOfMemoryError left PENDING in the JNIEnv. Eleven sites in this file
//  used the result without looking: `std::string(chars)` on a null pointer is
//  undefined behaviour, which on a phone means SIGSEGV and the whole process
//  gone, taking the voice with it. Several other sites in the same file DID
//  check (setLanguageHints, normalizeFancy, detectWindowOrSpans' two
//  fallbacks), so this was our own inconsistency rather than a decision.
//
//  It matters most where it is hottest: setReadingSettings reads seven strings
//  (processDirect read them once per utterance until 2026-11-20; now they come
//  when a setting changes), and setDetectSets reads the whole enabled-language
//  array whenever the language list changes.
//
//  AND THE KOTLIN SIDE WAS ALREADY WRITTEN FOR THIS. Every call into the core
//  is wrapped in `try { ... } catch (_: Throwable) {}` or falls back to
//  "UNKNOWN" -- so a native failure was always meant to be recoverable. A
//  segfault is the one failure that contract cannot survive, and returning
//  nullptr with the pending exception intact is what turns it back into the
//  Throwable those catches are waiting for.
//
//  A null jstring is NOT a failure: it is an empty string, which is what every
//  guarded site here already treated it as.
// ==========================================================================
// std::string -> jstring WITHOUT losing anything after a U+0000 (2026-09-30).
// NewStringUTF reads a C string, so a raw 0x00 byte ends it: everything after
// it was silently dropped. Two ways one gets here: the Kotlin side fills
// processDirect's buffer with REAL UTF-8, where U+0000 is one 0x00 byte, and
// the fold rebuilds text through appendCodepointUtf8, which writes 0x00 too.
// JNI's modified UTF-8 spells U+0000 as C0 80, so that is what it becomes; the
// Java string then holds the same U+0000 the caller sent. A function taking
// JNIEnv*, so the desktop slicer drops it with the entry points.
static jstring newJavaString(JNIEnv* env, const std::string& s){
    if(s.find('\0') == std::string::npos) return env->NewStringUTF(s.c_str());
    std::string m;
    m.reserve(s.size() + 8);
    for(char c : s){
        if(c == '\0'){ m += (char)0xC0; m += (char)0x80; }
        else m += c;
    }
    return env->NewStringUTF(m.c_str());
}
static bool jstringToStd(JNIEnv* env, jstring value, std::string& out){
    out.clear();
    if(!value) return true;
    // GetStringUTFRegion, not GetStringUTFChars (2026-09-23). Android's JNI
    // tips recommend it for exactly this: it copies into OUR buffer, so the VM
    // allocates nothing, there is nothing to release, and the OOM-null answer
    // the old call could give is gone. The bytes are the same modified UTF-8
    // (U+0000 as C0 80, which the span code relies on).
    jsize units = env->GetStringLength(value);
    jsize bytes = env->GetStringUTFLength(value);
    if(env->ExceptionCheck()) return false;
    out.resize((size_t)bytes + 1);
    env->GetStringUTFRegion(value, 0, units, &out[0]);
    if(env->ExceptionCheck()) { out.clear(); return false; }
    out.resize((size_t)bytes);
    return true;
}

// Defined beside nativeFoldAndDetect, which shares it; processDirect uses it
// to carry each chunk's spans in the same crossing.
static std::vector<std::string> foldAndSpansFlat(const std::string& text, bool singleStops, bool alreadyFolded = false, bool forRecord = false);
static std::vector<std::vector<std::string>> chunksSpansFlat(const std::vector<ChunkResult>& chunks, bool singleStops);
static jobjectArray toJavaStringArray(JNIEnv* env, jclass stringClass, const std::vector<std::string>& flat);
// String.getBytes(UTF_8), byte for byte (owner, 2026-10-01): the Kotlin side
// used to encode the text, copy it into a direct ByteBuffer and hand THAT over
// -- two copies and two allocations per span. It hands the String now, and this
// is the same encoder: real UTF-8, U+0000 as one 0x00, a supplementary
// character as four bytes, and a surrogate with no partner as '?', which is
// what the JDK and Android's libcore write for malformed input.
static std::string javaUtf8Bytes(const jchar* units, int len){
    std::string out; out.reserve((size_t)len*3);
    int j=0;
    while(j<len){
        int c=(int)units[j];
        if(c>=0xD800&&c<=0xDBFF){
            if(j+1<len&&units[j+1]>=0xDC00&&units[j+1]<=0xDFFF){
                c=0x10000+((c-0xD800)<<10)+(((int)units[j+1])-0xDC00); j+=2;
                out+=(char)(0xF0|(c>>18)); out+=(char)(0x80|((c>>12)&0x3F)); out+=(char)(0x80|((c>>6)&0x3F)); out+=(char)(0x80|(c&0x3F));
                continue;
            }
            out+='?'; j++; continue;
        }
        if(c>=0xDC00&&c<=0xDFFF){ out+='?'; j++; continue; }
        j++;
        if(c<0x80) out+=(char)c;
        else if(c<0x800){ out+=(char)(0xC0|(c>>6)); out+=(char)(0x80|(c&0x3F)); }
        else { out+=(char)(0xE0|(c>>12)); out+=(char)(0x80|((c>>6)&0x3F)); out+=(char)(0x80|(c&0x3F)); }
    }
    return out;
}
// ==========================================================================
//  JNI: setReadingSettings  (owner, 2026-11-20: "jo bhi item mili hai sabhi
//  fix kar do")
//  The settings processDirect reads with, set when they change. processDirect
//  took them on every call -- seven strings (the Latin and non-Latin fallback,
//  the mode, the number / punctuation / emoji specific languages, the neutral
//  default), each read across JNI twice (length, then bytes), once per
//  utterance, per locale span -- for values that change only when the user
//  changes a setting. The service now hands them over when they differ from
//  what the core holds (EasyVoiceTtsService.readingFor), and processDirect
//  reads ONE immutable snapshot, swapped whole like HintState: a reader takes
//  the mutex once and keeps a refcounted pointer.
//    codes:  latinFallback, nonLatinFallback, mode, numberSpecific,
//            punctuationSpecific, emojiSpecific, neutralDefault
//    values: numberMode, punctuationMode, emojiMode, punctuationInFlow,
//            smartNumber, smartNumberGroupSize, neutralType,
//            disableAdvancedDetection, detect, singleStops   (booleans 0/1)
// ==========================================================================
struct ReadingSettings {
    std::string latinFallback, nonLatinFallback, mode, neutralDefault;
    ReadingModes modes;
    int neutralType = 1;
    bool disableAdvancedDetection = false;
    bool detect = false;
    bool singleStops = false;
};
static std::mutex g_readingMutex;
static std::shared_ptr<const ReadingSettings> g_reading = std::make_shared<const ReadingSettings>();
static std::shared_ptr<const ReadingSettings> currentReading(){
    std::lock_guard<std::mutex> lock(g_readingMutex);
    return g_reading;
}
extern "C" JNIEXPORT void JNICALL
Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setReadingSettings(JNIEnv* env, jclass, jobjectArray jCodes, jintArray jValues){
    if(!jCodes || !jValues || env->GetArrayLength(jCodes) != 7 || env->GetArrayLength(jValues) != 10){
        jclass bad = env->FindClass("java/lang/IllegalArgumentException");
        if(bad) env->ThrowNew(bad, "setReadingSettings takes 7 codes and 10 values");
        return;
    }
    std::string codes[7];
    for(jsize i=0;i<7;i++){
        jstring one = (jstring)env->GetObjectArrayElement(jCodes, i);
        if(env->ExceptionCheck()) return;
        bool ok = jstringToStd(env, one, codes[i]);
        if(one) env->DeleteLocalRef(one);
        if(!ok) return;                           // exception pending
    }
    jint values[10];
    env->GetIntArrayRegion(jValues, 0, 10, values);
    if(env->ExceptionCheck()) return;
    std::shared_ptr<ReadingSettings> next = std::make_shared<ReadingSettings>();
    next->latinFallback = codes[0];
    next->nonLatinFallback = codes[1];
    next->mode = codes[2];
    next->modes.numberSpecific = codes[3];
    next->modes.punctuationSpecific = codes[4];
    next->modes.emojiSpecific = codes[5];
    next->neutralDefault = codes[6];
    next->modes.numberMode = (int)values[0];
    next->modes.punctuationMode = (int)values[1];
    next->modes.emojiMode = (int)values[2];
    next->modes.punctuationInFlow = (values[3] != 0);
    next->modes.smartNumber = (values[4] != 0);
    next->modes.smartNumberGroupSize = (int)values[5];
    next->neutralType = (int)values[6];
    next->disableAdvancedDetection = (values[7] != 0);
    next->detect = (values[8] != 0);
    next->singleStops = (values[9] != 0);
    std::lock_guard<std::mutex> lock(g_readingMutex);
    g_reading = std::move(next);
}
// ==========================================================================
//  JNI: processDirect
//  Answers the chunk list as a String array (owner, 2026-10-01): for each
//  chunk, the number of fields that follow, then type, kind, lang, text and,
//  for a detected chunk, its fold and spans. Each field is its own element,
//  so nothing has to be escaped or split: the old packed string needed
//  U+001D/U+001E/U+001F escaped inside the text, and an unescaped U+001E once
//  cost the rest of the utterance. It reads the settings setReadingSettings
//  last set (2026-11-20).
// ==========================================================================
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_processDirect(JNIEnv* env, jclass, jstring jText)
{
    jclass stringClass = stringClassRef(env);
    if(!stringClass) return nullptr;
    std::vector<std::string> flat;
    int textLen = jText ? (int)env->GetStringLength(jText) : 0;
    if(textLen<=0) return toJavaStringArray(env, stringClass, flat);
    std::vector<jchar> units((size_t)textLen);
    env->GetStringRegion(jText, 0, textLen, units.data());
    if(env->ExceptionCheck()) return nullptr;
    std::string rawInput = javaUtf8Bytes(units.data(), textLen);
    const std::shared_ptr<const ReadingSettings> reading = currentReading();
    const std::string& latinFallback = reading->latinFallback;
    const std::string& nonLatinFallback = reading->nonLatinFallback;
    const std::string& mode = reading->mode;
    const ReadingModes& modes = reading->modes;
    const std::string& neutralDefault = reading->neutralDefault;
    int neutralType = reading->neutralType;
    bool disableAdvancedDetection = reading->disableAdvancedDetection;
    // ONE sentence, the whole buffer (2026-10-01). It used to be split on 0x00,
    // a vestige: the Kotlin side fills this buffer with ONE span's real UTF-8 and
    // never puts a separator in it, so the only 0x00 that can arrive is a U+0000
    // in the text itself -- and buildMixChunks joins sentences with " ", so that
    // character became a space and was gone. AutoTTS's d0.t keeps U+0000 (Java's
    // \\s does not match it); buildMixChunks fed it whole agrees with d0.t on 192
    // U+0000 cases (segmenter harness, dual/mixed/multilingual x 4 mode ints).
    // Moved, not copied: rawInput is not read again (owner, 2026-10-06).
    std::vector<std::string> processed;
    processed.push_back(std::move(rawInput));
    bool detect = reading->detect;
    bool singleStops = reading->singleStops;
    // Every piece is MOVED into the answer (owner, 2026-10-06): the chunk and
    // its spans are not read again once the record is written.
    auto addRecord = [&flat](ChunkResult& chunk, std::vector<std::string>* extra){
        size_t n = 4 + (extra ? extra->size() : 0);
        flat.push_back(std::to_string(n));
        flat.push_back(std::to_string(chunk.type));
        flat.push_back("0");                       // the retired kind field
        flat.push_back(std::move(chunk.lang));
        flat.push_back(std::move(chunk.text));
        if (extra) flat.insert(flat.end(), std::make_move_iterator(extra->begin()), std::make_move_iterator(extra->end()));
    };
    if (mode == "mix") {
        auto chunks = buildMixChunks(processed, latinFallback, nonLatinFallback, modes, neutralDefault, neutralType, disableAdvancedDetection);
        // ONE CROSSING FOR THE WHOLE SPAN (owner, 2026-10-01). A chunk of type
        // 0, 1 or 2 is the one the caller hands to clsCLD2.e, so its fold and its
        // language spans ride in the same record -- exactly what
        // nativeFoldAndDetect answers for it, field for field: the folded text
        // (as "": the record's text is the fold), then lang / latin / text
        // triples (a span covering the whole chunk as ""). An empty chunk
        // carries nothing, because the caller answers it before detecting. The
        // chunks are named TOGETHER (chunksSpansFlat, 2026-11-03): they are one
        // utterance, and a sentence of a shared script is named once.
        std::vector<std::vector<std::string>> chunkSpans;
        if (detect) chunkSpans = chunksSpansFlat(chunks, singleStops);
        for(size_t i=0; i<chunks.size(); i++){
            if (detect && chunks[i].type >= 0 && chunks[i].type <= 2 && !chunks[i].text.empty()) addRecord(chunks[i], &chunkSpans[i]);
            else addRecord(chunks[i], nullptr);
        }
    } else if (mode == "dual") {
        auto chunks = buildMixChunks(processed, latinFallback, nonLatinFallback, modes, neutralDefault, neutralType, disableAdvancedDetection, true);
        for(size_t i=0; i<chunks.size(); i++) addRecord(chunks[i], nullptr);
    }
    return toJavaStringArray(env, stringClass, flat);
}

// ==========================================================================
//  ISO CODES AND JAVA COLLECTION-ORDER EMULATION
//  javaHashSetOrder is load-bearing: the family fallback takes the first
//  enabled member IN HashSet ORDER, so any other container is a different
//  voice. It models ANDROID's HashSet, which is not JDK 19+'s.
// ==========================================================================
// THE ISO MAP IS READ ON THE DETECTION PATH AND WRITTEN FROM TWO THREADS (2026-12-23, concurrency audit).
// initIsoMaps runs on the main thread from onCreate AND from every onSynthesizeText on the synthesis
// thread -- the Kotlin side says so in its own words at EasyVoiceTtsService's initIsoMaps comment, and its
// guard is set AFTER the call, so both can be inside setIsoMap at once while detection reads the map here.
// A rehash under a concurrent find is a native crash or a spinning synthesis thread, on the first
// utterance after start. The same shape every other global in this file uses: a mutex and an immutable
// snapshot. The writer builds a whole new map and swaps it in; the reader copies the pointer under the
// lock and then reads a map nothing can change.
static std::mutex g_iso2to3Mutex;
using IsoMapPtr = std::shared_ptr<const std::unordered_map<std::string,std::string>>;
static IsoMapPtr g_iso2to3 = std::make_shared<const std::unordered_map<std::string,std::string>>();
static std::string toIso3(const std::string& lang){
    // One copy: the part before any '-' / '_' (owner, 2026-10-01).
    std::string normalised(lang, 0, lang.find_first_of("-_"));
    for (char& ch : normalised) if (ch >= 'A' && ch <= 'Z') ch = (char)(ch - 'A' + 'a');
    std::string iso3 = normalised;
    if (normalised.size()==2){
        IsoMapPtr map; { std::lock_guard<std::mutex> lock(g_iso2to3Mutex); map = g_iso2to3; }
        auto found=map->find(normalised); if(found!=map->end() && !found->second.empty()) iso3=found->second;
    }
    if (iso3=="cmn"||iso3=="lzh"||iso3=="gan"||iso3=="hak") return "zho";
    return iso3;
}
static bool isLatinPunctuation(int codePoint){ return (codePoint>=33&&codePoint<=47)||(codePoint>=58&&codePoint<=64)||(codePoint>=91&&codePoint<=96)||(codePoint>=123&&codePoint<=126); }
static int firstValidCodePointU16(const jchar* units, int len){
    int j=0;
    while(j<len){
        jchar unit=units[j];
        if(!isJavaWhitespace((int)unit) && !isDecimalDigit((int)unit) && !isLatinPunctuation((int)unit)){
            if(unit>=0xD800&&unit<=0xDBFF&&j+1<len&&units[j+1]>=0xDC00&&units[j+1]<=0xDFFF)
                return 0x10000+((((int)unit)-0xD800)<<10)+(((int)units[j+1])-0xDC00);
            return (int)unit;
        }
        j++;
    }
    return -1;
}
static std::string utf16to8(const jchar* units, int len){
    std::string out; out.reserve((size_t)len*3);
    int j=0;
    while(j<len){
        int codePoint=(int)units[j];
        if(codePoint>=0xD800&&codePoint<=0xDBFF&&j+1<len&&units[j+1]>=0xDC00&&units[j+1]<=0xDFFF){ codePoint=0x10000+((codePoint-0xD800)<<10)+(((int)units[j+1])-0xDC00); j+=2; } else j++;
        // Modified UTF-8, because the string this stands in for reaches
        // AutoTTS's detector through GetStringUTFChars: U+0000 is C0 80 there,
        // never a bare NUL byte.
        if(codePoint==0){ out+=(char)0xC0; out+=(char)0x80; }
        else if(codePoint<0x80) out+=(char)codePoint;
        else if(codePoint<0x800){ out+=(char)(0xC0|(codePoint>>6)); out+=(char)(0x80|(codePoint&0x3F)); }
        else if(codePoint<0x10000){ out+=(char)(0xE0|(codePoint>>12)); out+=(char)(0x80|((codePoint>>6)&0x3F)); out+=(char)(0x80|(codePoint&0x3F)); }
        else { out+=(char)(0xF0|(codePoint>>18)); out+=(char)(0x80|((codePoint>>12)&0x3F)); out+=(char)(0x80|((codePoint>>6)&0x3F)); out+=(char)(0x80|(codePoint&0x3F)); }
    }
    return out;
}
static int javaStringHash(const std::string& text){ uint32_t hash=0; for(unsigned char ch: text) hash=hash*31u+(uint32_t)ch; return (int)hash; }
static uint32_t javaHashSpread(int hash){ uint32_t spreadBits=(uint32_t)hash; return spreadBits ^ (spreadBits>>16); }
static int javaTableSizeFor(int wanted){ if(wanted<=1) return 1; int size=wanted-1; size|=size>>1;size|=size>>2;size|=size>>4;size|=size>>8;size|=size>>16; return size+1; }
static std::vector<std::string> javaHashSetOrder(const std::vector<std::string>& inserted, int initialCapacity){
    int capacity=0, threshold=(initialCapacity>=0?javaTableSizeFor(initialCapacity):0), size=0;
    std::vector<std::vector<std::string>> buckets; std::unordered_set<std::string> keys;
    auto resize=[&](){ int newCap,newThreshold; if(capacity>0){newCap=capacity*2;newThreshold=threshold*2;} else if(threshold>0){newCap=threshold;newThreshold=(int)(newCap*0.75);} else {newCap=16;newThreshold=12;}
        std::vector<std::vector<std::string>> newBuckets(newCap); for(auto&bucket:buckets)for(auto&key:bucket) newBuckets[javaHashSpread(javaStringHash(key))&(newCap-1)].push_back(key); buckets.swap(newBuckets); capacity=newCap; threshold=newThreshold; };
    for(auto& key: inserted){ if(keys.count(key)) continue; if(buckets.empty()) resize(); buckets[javaHashSpread(javaStringHash(key))&(capacity-1)].push_back(key); keys.insert(key); size++; if(size>threshold) resize(); }
    std::vector<std::string> out; for(auto&bucket:buckets)for(auto&key:bucket) out.push_back(key); return out;
}
static std::string javaFamilyFallback(const std::string& primary, const std::vector<std::string>& fallbacks, const std::unordered_set<std::string>& enabled){
    std::vector<std::string> full; full.push_back(primary); for(auto& fallback: fallbacks) full.push_back(fallback);
    int initialCapacity=(int)(full.size()/0.75)+1; if(initialCapacity<16) initialCapacity=16;
    std::vector<std::string> famOrder = javaHashSetOrder(full, initialCapacity);
    std::vector<std::string> enabledInOrder; for(auto& code2: famOrder) if(enabled.count(code2)) enabledInOrder.push_back(code2);
    std::vector<std::string> ordered = javaHashSetOrder(enabledInOrder, -1);
    for(auto& code2: ordered) if(enabled.count(code2)) return code2;
    return "";
}

// ==========================================================================
//  SCRIPT FAMILIES             AutoTTS com/vnspeak/autotts/a.java
//  PROVEN: tools/verify/scriptfamily/run.sh -- 15 language sets over every
//  code point, iteration order included.
//  familyLangForCpFiltered and familyForCp are near-identical ladders and must
//  stay separate: the filtered one is GATED by which families are enabled, and
//  the gates change which branch a code point falls through to.
// ==========================================================================
static const char* FAMILY_LATIN[] = {"en","es","fr","de","it","pt","nl","sv","no","da","fi","pl","cs","sk","hu","ro","tr","id","ms","vi","tl","sw","hr","sr","sl","et","lv","lt","is","ga","cy","sq","mt"};
static const char* FAMILY_CYRILLIC[]   = {"ru","uk","be","bg","mk","sr","bs","hr","kk","ky","tg","mn","uz","tt","ba","cv","sah","ce","av","ab"};
static const char* FAMILY_ARABIC[]  = {"ar","fa","ur","ps","sd","ku","ckb","az","ks","ug","ha"};
static const char* FAMILY_PERSIAN[]    = {"fa","ur","ps","ku","ckb","sd","az","ks","ug"};
static const char* FAMILY_URDU[]    = {"ur","ps","sd","pa"};
static const char* FAMILY_DEVANAGARI[]  = {"hi","mr","ne","sa","kok","mai","bh","new","awa","bho","raj","hne"};
static const char* FAMILY_ETHIOPIC[]   = {"am","ti","om","aa","so","sid","wal","gez"};
static const char* FAMILY_CJK[]   = {"zh","ja","ko","vi"};
static const char* FAMILY_DIGIT[] = {"en","es","fr","de","it","pt","ru","ja","zh","ko","ar","hi"};
template <size_t N>
static bool anyLangEnabled(const std::unordered_set<std::string>& enabled, const char* const (&arr)[N]){
    for(size_t i=0;i<N;i++) if(enabled.count(arr[i])) return true;
    return false;
}
static std::string pickFamilyLang(const std::string& primary, const std::vector<std::string>& rest,
                          const std::unordered_set<std::string>& enabled){
    if(enabled.count(primary)) return primary;
    return javaFamilyFallback(primary, rest, enabled);
}
template <size_t N>
static std::string pickFamilyLangArr(const char* const (&arr)[N], const std::unordered_set<std::string>& enabled){
    std::vector<std::string> rest; for(size_t i=1;i<N;i++) rest.push_back(arr[i]);
    return pickFamilyLang(arr[0], rest, enabled);
}
static std::string familyLangForCpFiltered(int codePoint, const std::unordered_set<std::string>& enabled){
    auto hasLatin = [&]() -> bool { return anyLangEnabled(enabled, FAMILY_LATIN); };
    auto hasCyrillic = [&]() -> bool { return anyLangEnabled(enabled, FAMILY_CYRILLIC); };
    auto hasArabic = [&]() -> bool { return anyLangEnabled(enabled, FAMILY_ARABIC); };
    auto hasThaana = [&]() -> bool { return enabled.count("dv") > 0; };
    auto hasDevanagari = [&]() -> bool { return anyLangEnabled(enabled, FAMILY_DEVANAGARI); };
    auto hasCjk = [&]() -> bool { return anyLangEnabled(enabled, FAMILY_CJK); };
    auto hasGreek = [&]() -> bool { return enabled.count("el") || enabled.count("grc") || enabled.count("pnt"); };
    auto hasBengali = [&]() -> bool { return enabled.count("bn") || enabled.count("as") || enabled.count("mni"); };
    auto hasThai = [&]() -> bool { return enabled.count("th") || enabled.count("nod") || enabled.count("sou") || enabled.count("tts"); };
    auto hasHangul = [&]() -> bool { return enabled.count("ko") > 0; };
    auto hasKana = [&]() -> bool { return enabled.count("ja") || enabled.count("ain"); };
    auto hasHebrew = [&]() -> bool { return enabled.count("he") || enabled.count("yi") || enabled.count("lad"); };
    auto hasArmenian = [&]() -> bool { return enabled.count("hy") > 0; };
    auto hasGeorgian = [&]() -> bool { return enabled.count("ka") || enabled.count("xmf") || enabled.count("lzz"); };
    auto hasEthiopic = [&]() -> bool { return anyLangEnabled(enabled, FAMILY_ETHIOPIC); };
    auto hasSouthIndic = [&]() -> bool { return enabled.count("pa") || enabled.count("gu") || enabled.count("or") || enabled.count("ta") ||
                enabled.count("te") || enabled.count("kn") || enabled.count("ml") || enabled.count("si") || enabled.count("tcy"); };
    auto hasSeAsian = [&]() -> bool { return enabled.count("lo") || enabled.count("hnx") || enabled.count("bo") || enabled.count("dz") ||
                enabled.count("my") || enabled.count("shn") || enabled.count("kar") || enabled.count("mnw") || enabled.count("km"); };
    auto hasMongolian = [&]() -> bool { return enabled.count("mn") || enabled.count("mnc") || enabled.count("xal"); };
    if(codePoint>=48 && codePoint<=57) return pickFamilyLangArr(FAMILY_DIGIT, enabled);
    if((codePoint>=32&&codePoint<=47)||(codePoint>=58&&codePoint<=64)||(codePoint>=91&&codePoint<=96)||(codePoint>=123&&codePoint<=126)||(codePoint>=8192&&codePoint<=8303)) return "";
    // The 18 gates are asked LAZILY (owner, 2026-10-01): each was a handful of
    // hash lookups, all 18 computed on every call although a code point reaches
    // one or two of them. Every test below now checks the code point's range
    // FIRST and the gate second; both are pure, so swapping the && only skips
    // work. The Latin block's ranges are exactly 65-90, 97-122, 192-591 and
    // 7840-7929 (every code point listed inside it falls in those), so outside
    // them the block could never return and the gate is not asked.
    // PROVEN: tools/verify/scriptfamily/run.sh, every code point x 15 sets.
    if(((codePoint>=65&&codePoint<=90)||(codePoint>=97&&codePoint<=122)||(codePoint>=192&&codePoint<=591)||(codePoint>=7840&&codePoint<=7929)) && hasLatin()){
        if(codePoint==192||codePoint==194||codePoint==199||codePoint==200||codePoint==201||codePoint==202||codePoint==203||codePoint==206||codePoint==207||codePoint==212||codePoint==217||
           codePoint==219||codePoint==224||codePoint==226||codePoint==231||codePoint==232||codePoint==233||codePoint==234||codePoint==235||codePoint==238||codePoint==239||codePoint==244||
           codePoint==249||codePoint==251||codePoint==338||codePoint==339) return pickFamilyLang("fr", {"ca","oc"}, enabled);
        if(codePoint==193||codePoint==205||codePoint==209||codePoint==211||codePoint==218||codePoint==225||codePoint==237||codePoint==241||codePoint==243||codePoint==250)
            return pickFamilyLang("es", {"pt","gl","ca"}, enabled);
        if(codePoint==196||codePoint==214||codePoint==220||codePoint==228||codePoint==246||codePoint==252||codePoint==223) return pickFamilyLang("de", {"lb"}, enabled);
        if(codePoint==197||codePoint==198||codePoint==216||codePoint==229||codePoint==230||codePoint==248) return pickFamilyLang("no", {"da","sv","is","fo"}, enabled);
        if(codePoint==260||codePoint==261||codePoint==262||codePoint==263||codePoint==280||codePoint==281||codePoint==321||codePoint==322||codePoint==323||codePoint==324||codePoint==346||
           codePoint==347||codePoint==377||codePoint==378||codePoint==379||codePoint==380) return pickFamilyLang("pl", {}, enabled);
        if(codePoint==268||codePoint==269||codePoint==270||codePoint==271||codePoint==282||codePoint==283||codePoint==327||codePoint==328||codePoint==344||codePoint==345||codePoint==352||
           codePoint==353||codePoint==356||codePoint==357||codePoint==366||codePoint==367||codePoint==381||codePoint==382) return pickFamilyLang("cs", {"sk"}, enabled);
        if((codePoint>=7840&&codePoint<=7929)||codePoint==272||codePoint==273||codePoint==416||codePoint==417||codePoint==431||codePoint==432) return pickFamilyLang("vi", {}, enabled);
        if((codePoint>=65&&codePoint<=90)||(codePoint>=97&&codePoint<=122)) return pickFamilyLangArr(FAMILY_LATIN, enabled);
        if((codePoint>=192&&codePoint<=255)||(codePoint>=256&&codePoint<=591)) return pickFamilyLangArr(FAMILY_LATIN, enabled);
    }
    if(((codePoint>=880&&codePoint<=1023)||(codePoint>=7936&&codePoint<=8191)) && hasGreek()) return pickFamilyLang("el", {"grc","pnt"}, enabled);
    if(((codePoint>=1024&&codePoint<=1279)||(codePoint>=1280&&codePoint<=1327)) && hasCyrillic()){
        if(codePoint==1028||codePoint==1108||codePoint==1030||codePoint==1110||codePoint==1031||codePoint==1111||codePoint==1168||codePoint==1169) return pickFamilyLang("uk", {}, enabled);
        if(codePoint==1026||codePoint==1106||codePoint==1032||codePoint==1112||codePoint==1033||codePoint==1113||codePoint==1034||codePoint==1114||codePoint==1035||codePoint==1115||
           codePoint==1039||codePoint==1119) return pickFamilyLang("sr", {"bs","hr"}, enabled);
        if(codePoint==1066||codePoint==1098) return pickFamilyLang("bg", {"mk"}, enabled);
        if(codePoint==1186||codePoint==1187||codePoint==1170||codePoint==1171||codePoint==1200||codePoint==1201||codePoint==1198||codePoint==1199||codePoint==1240||codePoint==1241)
            return pickFamilyLang("kk", {"ky"}, enabled);
        if(codePoint==1025||codePoint==1105||codePoint==1069||codePoint==1101||codePoint==1067||codePoint==1099) return pickFamilyLang("ru", {"be"}, enabled);
        return pickFamilyLangArr(FAMILY_CYRILLIC, enabled);
    }
    if(((codePoint>=1328&&codePoint<=1423)||(codePoint>=64256&&codePoint<=64279)) && hasArmenian()) return pickFamilyLang("hy", {}, enabled);
    if(((codePoint>=1424&&codePoint<=1535)||(codePoint>=64285&&codePoint<=64335)) && hasHebrew()) return pickFamilyLang("he", {"yi","lad"}, enabled);
    if(((codePoint>=1536&&codePoint<=1791)||(codePoint>=1872&&codePoint<=1919)||(codePoint>=2208&&codePoint<=2303)||(codePoint>=64336&&codePoint<=65023)||(codePoint>=65136&&codePoint<=65279)) && hasArabic()){
        if(codePoint==1657||codePoint==1672||codePoint==1681||codePoint==1729||codePoint==1746) return pickFamilyLang("ur", {"pa"}, enabled);
        if(codePoint==1665||codePoint==1669||codePoint==1673||codePoint==1683||codePoint==1686||codePoint==1690||codePoint==1724||codePoint==1744) return pickFamilyLang("ps", {}, enabled);
        if(codePoint>=1658&&codePoint<=1661) return pickFamilyLang("sd", {}, enabled);
        if(codePoint==1742||codePoint==1685||codePoint==1717||codePoint==1734) return pickFamilyLang("ku", {"ckb"}, enabled);
        if(codePoint==1722||codePoint==1726) return pickFamilyLangArr(FAMILY_URDU, enabled);
        if(codePoint==1662||codePoint==1670||codePoint==1688||codePoint==1711) return pickFamilyLangArr(FAMILY_PERSIAN, enabled);
        return pickFamilyLang("ar", {}, enabled);
    }
    if(codePoint>=1920 && codePoint<=1983 && hasThaana()) return "dv";
    if(((codePoint>=2304&&codePoint<=2431)||(codePoint>=43232&&codePoint<=43263)) && hasDevanagari()){
        if(codePoint!=2355) return pickFamilyLangArr(FAMILY_DEVANAGARI, enabled);
        return pickFamilyLang("mr", {"kok"}, enabled);
    }
    if(codePoint>=2432 && codePoint<=2559 && hasBengali()){
        if(codePoint==2544||codePoint==2545) return pickFamilyLang("as", {}, enabled);
        return pickFamilyLang("bn", {"as","mni"}, enabled);
    }
    if(codePoint>=2560 && codePoint<=3583 && hasSouthIndic()){
        if(codePoint>=2560&&codePoint<=2687) return pickFamilyLang("pa", {}, enabled);
        if(codePoint>=2688&&codePoint<=2815) return pickFamilyLang("gu", {}, enabled);
        if(codePoint>=2816&&codePoint<=2943) return pickFamilyLang("or", {}, enabled);
        if(codePoint>=2944&&codePoint<=3071) return pickFamilyLang("ta", {"kn"}, enabled);
        if(codePoint>=3072&&codePoint<=3199) return pickFamilyLang("te", {}, enabled);
        if(codePoint>=3200&&codePoint<=3327) return pickFamilyLang("kn", {"tcy"}, enabled);
        if(codePoint>=3328&&codePoint<=3455) return pickFamilyLang("ml", {}, enabled);
        if(codePoint>=3456&&codePoint<=3583) return pickFamilyLang("si", {}, enabled);
    }
    if(codePoint>=3584 && codePoint<=3711 && hasThai()) return pickFamilyLang("th", {"nod","sou","tts"}, enabled);
    if(((codePoint>=3712&&codePoint<=4255)||(codePoint>=43616&&codePoint<=43647)||(codePoint>=6016&&codePoint<=6143)||(codePoint>=6624&&codePoint<=6655)) && hasSeAsian()){
        if(codePoint>=3712&&codePoint<=3839) return pickFamilyLang("lo", {"hnx"}, enabled);
        if(codePoint>=3840&&codePoint<=4095) return pickFamilyLang("bo", {"dz"}, enabled);
        if((codePoint>=4096&&codePoint<=4255)||(codePoint>=43616&&codePoint<=43647)) return pickFamilyLang("my", {"shn","kar","mnw"}, enabled);
        if((codePoint>=6016&&codePoint<=6143)||(codePoint>=6624&&codePoint<=6655)) return pickFamilyLang("km", {}, enabled);
    }
    if(((codePoint>=4256&&codePoint<=4351)||(codePoint>=11520&&codePoint<=11567)) && hasGeorgian()) return pickFamilyLang("ka", {"xmf","lzz"}, enabled);
    if(((codePoint>=4352&&codePoint<=4607)||(codePoint>=12592&&codePoint<=12687)||(codePoint>=43360&&codePoint<=43391)||(codePoint>=44032&&codePoint<=55215)||(codePoint>=55216&&codePoint<=55295)) && hasHangul())
        return pickFamilyLang("ko", {}, enabled);
    if(((codePoint>=4608&&codePoint<=4991)||(codePoint>=4992&&codePoint<=5023)||(codePoint>=11648&&codePoint<=11743)) && hasEthiopic()) return pickFamilyLangArr(FAMILY_ETHIOPIC, enabled);
    if(((codePoint>=6144&&codePoint<=6319)||(codePoint>=71264&&codePoint<=71295)) && hasMongolian()) return pickFamilyLang("mn", {"mnc","xal"}, enabled);
    if(codePoint>=12288 && codePoint<=12351 && hasCjk()) return pickFamilyLangArr(FAMILY_CJK, enabled);
    if(((codePoint>=12352&&codePoint<=12543)||(codePoint>=12784&&codePoint<=12799)||(codePoint>=110592&&codePoint<=110959)) && hasKana()){
        if((codePoint>=12352&&codePoint<=12447)||(codePoint>=110592&&codePoint<=110847)||(codePoint>=110848&&codePoint<=110895)) return pickFamilyLang("ja", {}, enabled);
        if((codePoint>=12448&&codePoint<=12543)||(codePoint>=12784&&codePoint<=12799)||(codePoint>=110896&&codePoint<=110959)) return pickFamilyLang("ja", {"ain"}, enabled);
    }
    if(((codePoint>=19968&&codePoint<=40959)||(codePoint>=13312&&codePoint<=19903)||(codePoint>=131072&&codePoint<=173791)||(codePoint>=173824&&codePoint<=177983)||
               (codePoint>=177984&&codePoint<=178207)||(codePoint>=178208&&codePoint<=183983)||(codePoint>=183984&&codePoint<=191471)||
               (codePoint>=196608&&codePoint<=201551)||(codePoint>=201552&&codePoint<=205743)) && hasCjk())
        return pickFamilyLangArr(FAMILY_CJK, enabled);
    // A letter, mark or digit none of a.java's block ranges reached: its Script
    // in the current Unicode picks the same family a.java gives that script
    // (owner, 2026-10-06). a.java's blocks are Unicode ~6 -- Greek Extended was
    // there, Cyrillic Extended-C, Latin Extended-E, Kana Supplement, Hangul
    // Jamo Extended-B, CJK Extensions I/J and the rest were not.
    switch (uniValue(kUniFamilyScript, codePoint, 0)) {
        case 1: return hasLatin() ? pickFamilyLangArr(FAMILY_LATIN, enabled) : "";
        case 2: return hasGreek() ? pickFamilyLang("el", {"grc","pnt"}, enabled) : "";
        case 3: return hasCyrillic() ? pickFamilyLangArr(FAMILY_CYRILLIC, enabled) : "";
        case 4: return hasArmenian() ? pickFamilyLang("hy", {}, enabled) : "";
        case 5: return hasHebrew() ? pickFamilyLang("he", {"yi","lad"}, enabled) : "";
        case 6: return hasArabic() ? pickFamilyLang("ar", {}, enabled) : "";
        case 7: return hasThaana() ? "dv" : "";
        case 8: return hasDevanagari() ? pickFamilyLangArr(FAMILY_DEVANAGARI, enabled) : "";
        case 9: return hasBengali() ? pickFamilyLang("bn", {"as","mni"}, enabled) : "";
        case 10: return hasSouthIndic() ? pickFamilyLang("pa", {}, enabled) : "";
        case 11: return hasSouthIndic() ? pickFamilyLang("gu", {}, enabled) : "";
        case 12: return hasSouthIndic() ? pickFamilyLang("or", {}, enabled) : "";
        case 13: return hasSouthIndic() ? pickFamilyLang("ta", {"kn"}, enabled) : "";
        case 14: return hasSouthIndic() ? pickFamilyLang("te", {}, enabled) : "";
        case 15: return hasSouthIndic() ? pickFamilyLang("kn", {"tcy"}, enabled) : "";
        case 16: return hasSouthIndic() ? pickFamilyLang("ml", {}, enabled) : "";
        case 17: return hasSouthIndic() ? pickFamilyLang("si", {}, enabled) : "";
        case 18: return hasThai() ? pickFamilyLang("th", {"nod","sou","tts"}, enabled) : "";
        case 19: return hasSeAsian() ? pickFamilyLang("lo", {"hnx"}, enabled) : "";
        case 20: return hasSeAsian() ? pickFamilyLang("bo", {"dz"}, enabled) : "";
        case 21: return hasSeAsian() ? pickFamilyLang("my", {"shn","kar","mnw"}, enabled) : "";
        case 22: return hasGeorgian() ? pickFamilyLang("ka", {"xmf","lzz"}, enabled) : "";
        case 23: return hasHangul() ? pickFamilyLang("ko", {}, enabled) : "";
        case 24: return hasEthiopic() ? pickFamilyLangArr(FAMILY_ETHIOPIC, enabled) : "";
        case 25: return hasSeAsian() ? pickFamilyLang("km", {}, enabled) : "";
        case 26: return hasMongolian() ? pickFamilyLang("mn", {"mnc","xal"}, enabled) : "";
        case 27: return hasKana() ? pickFamilyLang("ja", {}, enabled) : "";
        case 28: return hasKana() ? pickFamilyLang("ja", {"ain"}, enabled) : "";
        case 29: return hasCjk() ? pickFamilyLangArr(FAMILY_CJK, enabled) : "";
        default: return "";
    }
}
struct LangFamily { const char* primary; std::vector<std::string> members; };
static LangFamily familyForCp(int codePoint){
    auto makeFamily=[&](const char* primaryCode, std::initializer_list<const char*> rest){
        LangFamily family; family.primary=primaryCode; family.members.push_back(primaryCode);
        for(auto member: rest) family.members.push_back(member); return family; };
    auto famFromArray=[&](const char* const* arr, size_t count){
        LangFamily family; family.primary=arr[0];
        for(size_t i=0;i<count;i++) family.members.push_back(arr[i]); return family; };
    if(codePoint>=48 && codePoint<=57) return famFromArray(FAMILY_DIGIT, sizeof(FAMILY_DIGIT)/sizeof(FAMILY_DIGIT[0]));
    if((codePoint>=32&&codePoint<=47)||(codePoint>=58&&codePoint<=64)||(codePoint>=91&&codePoint<=96)||(codePoint>=123&&codePoint<=126)||(codePoint>=8192&&codePoint<=8303))
        return makeFamily("zz", {});
    if(codePoint==192||codePoint==194||codePoint==199||codePoint==200||codePoint==201||codePoint==202||codePoint==203||codePoint==206||codePoint==207||codePoint==212||codePoint==217||
       codePoint==219||codePoint==224||codePoint==226||codePoint==231||codePoint==232||codePoint==233||codePoint==234||codePoint==235||codePoint==238||codePoint==239||codePoint==244||
       codePoint==249||codePoint==251||codePoint==338||codePoint==339) return makeFamily("fr", {"ca","oc"});
    if(codePoint==193||codePoint==205||codePoint==209||codePoint==211||codePoint==218||codePoint==225||codePoint==237||codePoint==241||codePoint==243||codePoint==250)
        return makeFamily("es", {"pt","gl","ca"});
    if(codePoint==196||codePoint==214||codePoint==220||codePoint==228||codePoint==246||codePoint==252||codePoint==223) return makeFamily("de", {"lb"});
    if(codePoint==197||codePoint==198||codePoint==216||codePoint==229||codePoint==230||codePoint==248) return makeFamily("no", {"da","sv","is","fo"});
    if(codePoint==260||codePoint==261||codePoint==262||codePoint==263||codePoint==280||codePoint==281||codePoint==321||codePoint==322||codePoint==323||codePoint==324||codePoint==346||
       codePoint==347||codePoint==377||codePoint==378||codePoint==379||codePoint==380) return makeFamily("pl", {});
    if(codePoint==268||codePoint==269||codePoint==270||codePoint==271||codePoint==282||codePoint==283||codePoint==327||codePoint==328||codePoint==344||codePoint==345||codePoint==352||
       codePoint==353||codePoint==356||codePoint==357||codePoint==366||codePoint==367||codePoint==381||codePoint==382) return makeFamily("cs", {"sk"});
    if((codePoint>=7840&&codePoint<=7929)||codePoint==272||codePoint==273||codePoint==416||codePoint==417||codePoint==431||codePoint==432) return makeFamily("vi", {});
    if((codePoint>=65&&codePoint<=90)||(codePoint>=97&&codePoint<=122)) return famFromArray(FAMILY_LATIN, sizeof(FAMILY_LATIN)/sizeof(FAMILY_LATIN[0]));
    if((codePoint>=192&&codePoint<=255)||(codePoint>=256&&codePoint<=591)) return famFromArray(FAMILY_LATIN, sizeof(FAMILY_LATIN)/sizeof(FAMILY_LATIN[0]));
    if((codePoint>=880&&codePoint<=1023)||(codePoint>=7936&&codePoint<=8191)) return makeFamily("el", {"grc","pnt"});
    if((codePoint>=1024&&codePoint<=1279)||(codePoint>=1280&&codePoint<=1327)){
        if(codePoint==1028||codePoint==1108||codePoint==1030||codePoint==1110||codePoint==1031||codePoint==1111||codePoint==1168||codePoint==1169) return makeFamily("uk", {});
        if(codePoint==1026||codePoint==1106||codePoint==1032||codePoint==1112||codePoint==1033||codePoint==1113||codePoint==1034||codePoint==1114||codePoint==1035||codePoint==1115||
           codePoint==1039||codePoint==1119) return makeFamily("sr", {"bs","hr"});
        if(codePoint==1066||codePoint==1098) return makeFamily("bg", {"mk"});
        if(codePoint==1186||codePoint==1187||codePoint==1170||codePoint==1171||codePoint==1200||codePoint==1201||codePoint==1198||codePoint==1199||codePoint==1240||codePoint==1241)
            return makeFamily("kk", {"ky"});
        if(codePoint==1025||codePoint==1105||codePoint==1069||codePoint==1101||codePoint==1067||codePoint==1099) return makeFamily("ru", {"be"});
        return famFromArray(FAMILY_CYRILLIC, sizeof(FAMILY_CYRILLIC)/sizeof(FAMILY_CYRILLIC[0]));
    }
    if((codePoint>=1328&&codePoint<=1423)||(codePoint>=64256&&codePoint<=64279)) return makeFamily("hy", {});
    if((codePoint>=1424&&codePoint<=1535)||(codePoint>=64285&&codePoint<=64335)) return makeFamily("he", {"yi","lad"});
    if((codePoint>=1536&&codePoint<=1791)||(codePoint>=1872&&codePoint<=1919)||(codePoint>=2208&&codePoint<=2303)||(codePoint>=64336&&codePoint<=65023)||(codePoint>=65136&&codePoint<=65279)){
        if(codePoint==1657||codePoint==1672||codePoint==1681||codePoint==1729||codePoint==1746) return makeFamily("ur", {"pa"});
        if(codePoint==1665||codePoint==1669||codePoint==1673||codePoint==1683||codePoint==1686||codePoint==1690||codePoint==1724||codePoint==1744) return makeFamily("ps", {});
        if(codePoint>=1658&&codePoint<=1661) return makeFamily("sd", {});
        if(codePoint==1742||codePoint==1685||codePoint==1717||codePoint==1734) return makeFamily("ku", {"ckb"});
        if(codePoint==1722||codePoint==1726) return famFromArray(FAMILY_URDU, sizeof(FAMILY_URDU)/sizeof(FAMILY_URDU[0]));
        if(codePoint==1662||codePoint==1670||codePoint==1688||codePoint==1711) return famFromArray(FAMILY_PERSIAN, sizeof(FAMILY_PERSIAN)/sizeof(FAMILY_PERSIAN[0]));
        return makeFamily("ar", {});
    }
    if(codePoint>=1920&&codePoint<=1983) return makeFamily("dv", {});
    if((codePoint>=2304&&codePoint<=2431)||(codePoint>=43232&&codePoint<=43263)){
        if(codePoint==2355) return makeFamily("mr", {"kok"});
        return famFromArray(FAMILY_DEVANAGARI, sizeof(FAMILY_DEVANAGARI)/sizeof(FAMILY_DEVANAGARI[0]));
    }
    if(codePoint>=2432&&codePoint<=2559){
        if(codePoint==2544||codePoint==2545) return makeFamily("as", {});
        return makeFamily("bn", {"as","mni"});
    }
    if(codePoint>=2560&&codePoint<=2687) return makeFamily("pa", {});
    if(codePoint>=2688&&codePoint<=2815) return makeFamily("gu", {});
    if(codePoint>=2816&&codePoint<=2943) return makeFamily("or", {});
    if(codePoint>=2944&&codePoint<=3071) return makeFamily("ta", {"kn"});
    if(codePoint>=3072&&codePoint<=3199) return makeFamily("te", {});
    if(codePoint>=3200&&codePoint<=3327) return makeFamily("kn", {"tcy"});
    if(codePoint>=3328&&codePoint<=3455) return makeFamily("ml", {});
    if(codePoint>=3456&&codePoint<=3583) return makeFamily("si", {});
    if(codePoint>=3584&&codePoint<=3711) return makeFamily("th", {"nod","sou","tts"});
    if(codePoint>=3712&&codePoint<=3839) return makeFamily("lo", {"hnx"});
    if(codePoint>=3840&&codePoint<=4095) return makeFamily("bo", {"dz"});
    if((codePoint>=4096&&codePoint<=4255)||(codePoint>=43616&&codePoint<=43647)) return makeFamily("my", {"shn","kar","mnw"});
    if((codePoint>=4256&&codePoint<=4351)||(codePoint>=11520&&codePoint<=11567)) return makeFamily("ka", {"xmf","lzz"});
    if((codePoint>=4352&&codePoint<=4607)||(codePoint>=12592&&codePoint<=12687)||(codePoint>=43360&&codePoint<=43391)||(codePoint>=44032&&codePoint<=55215)||(codePoint>=55216&&codePoint<=55295))
        return makeFamily("ko", {});
    if((codePoint>=4608&&codePoint<=4991)||(codePoint>=4992&&codePoint<=5023)||(codePoint>=11648&&codePoint<=11743))
        return famFromArray(FAMILY_ETHIOPIC, sizeof(FAMILY_ETHIOPIC)/sizeof(FAMILY_ETHIOPIC[0]));
    if((codePoint>=6016&&codePoint<=6143)||(codePoint>=6624&&codePoint<=6655)) return makeFamily("km", {});
    if((codePoint>=6144&&codePoint<=6319)||(codePoint>=71264&&codePoint<=71295)) return makeFamily("mn", {"mnc","xal"});
    if(codePoint>=12288&&codePoint<=12351) return famFromArray(FAMILY_CJK, sizeof(FAMILY_CJK)/sizeof(FAMILY_CJK[0]));
    if((codePoint>=12352&&codePoint<=12447)||(codePoint>=110592&&codePoint<=110847)||(codePoint>=110848&&codePoint<=110895)) return makeFamily("ja", {});
    if((codePoint>=12448&&codePoint<=12543)||(codePoint>=12784&&codePoint<=12799)||(codePoint>=110896&&codePoint<=110959)) return makeFamily("ja", {"ain"});
    if((codePoint>=19968&&codePoint<=40959)||(codePoint>=13312&&codePoint<=19903)||(codePoint>=131072&&codePoint<=173791)||(codePoint>=173824&&codePoint<=177983)||
       (codePoint>=177984&&codePoint<=178207)||(codePoint>=178208&&codePoint<=183983)||(codePoint>=183984&&codePoint<=191471)||
       (codePoint>=196608&&codePoint<=201551)||(codePoint>=201552&&codePoint<=205743)) return famFromArray(FAMILY_CJK, sizeof(FAMILY_CJK)/sizeof(FAMILY_CJK[0]));
    if((codePoint>=126976&&codePoint<=127023)||(codePoint>=127744&&codePoint<=129535)||(codePoint>=129648&&codePoint<=129791)||(codePoint>=9728&&codePoint<=9983)||(codePoint>=9984&&codePoint<=10175))
        return makeFamily("zz", {});
    if((codePoint>=119808&&codePoint<=120831)||(codePoint>=8448&&codePoint<=8527)||(codePoint>=8704&&codePoint<=8959)) return makeFamily("zz", {});
    if(codePoint>=65536&&codePoint<=65663) return makeFamily("grc", {});
    if(codePoint>=66304&&codePoint<=66351) return makeFamily("la", {});
    if(codePoint>=66352&&codePoint<=66383) return makeFamily("got", {});
    if(codePoint>=66560&&codePoint<=66639) return makeFamily("en", {});
    if(codePoint>=67584&&codePoint<=67647) return makeFamily("grc", {});
    if(codePoint>=68096&&codePoint<=68191) return makeFamily("sa", {});
    if((codePoint>=77824&&codePoint<=78895)||(codePoint>=78896&&codePoint<=78943)) return makeFamily("egy", {});
    if((codePoint>=73728&&codePoint<=74751)||(codePoint>=74752&&codePoint<=74879)) return makeFamily("akk", {});
    // The same Script fallback as familyLangForCpFiltered's (owner, 2026-10-06).
    switch (uniValue(kUniFamilyScript, codePoint, 0)) {
        case 1: return famFromArray(FAMILY_LATIN, sizeof(FAMILY_LATIN)/sizeof(FAMILY_LATIN[0]));
        case 2: return makeFamily("el", {"grc","pnt"});
        case 3: return famFromArray(FAMILY_CYRILLIC, sizeof(FAMILY_CYRILLIC)/sizeof(FAMILY_CYRILLIC[0]));
        case 4: return makeFamily("hy", {});
        case 5: return makeFamily("he", {"yi","lad"});
        case 6: return makeFamily("ar", {});
        case 7: return makeFamily("dv", {});
        case 8: return famFromArray(FAMILY_DEVANAGARI, sizeof(FAMILY_DEVANAGARI)/sizeof(FAMILY_DEVANAGARI[0]));
        case 9: return makeFamily("bn", {"as","mni"});
        case 10: return makeFamily("pa", {});
        case 11: return makeFamily("gu", {});
        case 12: return makeFamily("or", {});
        case 13: return makeFamily("ta", {"kn"});
        case 14: return makeFamily("te", {});
        case 15: return makeFamily("kn", {"tcy"});
        case 16: return makeFamily("ml", {});
        case 17: return makeFamily("si", {});
        case 18: return makeFamily("th", {"nod","sou","tts"});
        case 19: return makeFamily("lo", {"hnx"});
        case 20: return makeFamily("bo", {"dz"});
        case 21: return makeFamily("my", {"shn","kar","mnw"});
        case 22: return makeFamily("ka", {"xmf","lzz"});
        case 23: return makeFamily("ko", {});
        case 24: return famFromArray(FAMILY_ETHIOPIC, sizeof(FAMILY_ETHIOPIC)/sizeof(FAMILY_ETHIOPIC[0]));
        case 25: return makeFamily("km", {});
        case 26: return makeFamily("mn", {"mnc","xal"});
        case 27: return makeFamily("ja", {});
        case 28: return makeFamily("ja", {"ain"});
        case 29: return famFromArray(FAMILY_CJK, sizeof(FAMILY_CJK)/sizeof(FAMILY_CJK[0]));
        default: return makeFamily("un", {});
    }
}
static std::string familyLangForCp(int codePoint, const std::unordered_set<std::string>& okIso3){
    LangFamily family = familyForCp(codePoint);
    auto isRoutable=[&](const std::string& langCode){ return okIso3.count(toIso3(langCode)) > 0; };
    if(family.primary && isRoutable(family.primary)) return family.primary;
    int initialCapacity=(int)(family.members.size()/0.75)+1; if(initialCapacity<16) initialCapacity=16;
    for(const auto& member : javaHashSetOrder(family.members, initialCapacity)) if(isRoutable(member)) return member;
    return "";
}
static std::string scriptLangForCpFiltered(int codePoint, const std::unordered_set<std::string>& enabled,
                                       const std::unordered_set<std::string>& okIso3, std::string* logBuf){
    std::string res = enabled.empty() ? familyLangForCp(codePoint, okIso3) : familyLangForCpFiltered(codePoint, enabled);
    // The hex is formatted only when there is a log to put it in.
    if(logBuf){ char hex[16]; snprintf(hex,sizeof(hex),"%x",codePoint);
        *logBuf += std::string("[SCRIPT] a.e cp=U+")+hex+" → "+(res.empty()?"null":res)+"\n"; }
    return res;
}

// ==========================================================================
//  DETECTOR                    AutoTTS clsCLD2.d / libcld2.so getLanguage 0x6523c8
//  CLD2 is the only detector. The CLD3 arm that used to sit beside it was
//  removed on 2026-09-02 at the owner's instruction -- see CLAUDE.md.
// ==========================================================================
// ==========================================================================
//  CLD2 ANSWER CACHE (owner, 2026-10-01)
//  A screen reader says the same short labels again and again ("Settings",
//  "Back", a contact's name), and each one cost a full CLD2 call. CLD2 keeps no
//  state between calls, so for the same bytes it gives the same answer; the
//  span answer also depends on the script and on the hint state, so a span
//  entry is keyed by script + bytes and the whole span table is dropped when
//  the hint state changes (the pointer is kept, so it cannot be reused). One
//  cache per thread: no lock, and nothing shared. At most kCld2CacheMax
//  entries each, cleared when full.
// ==========================================================================
// CLD2's answer for one sentence of a shared script (nameSharedSentences).
struct Cld2Unit { CLD2::Language summary; CLD2::Language lang3[3]; int percent3[3]; bool reliable; };
struct Cld2Cache {
    std::shared_ptr<const void> spanHints;                      // the HintState the span entries belong to
    std::unordered_map<std::string, std::string> spans;         // script byte + span bytes -> language
    std::unordered_map<std::string, std::string> windows;       // window bytes -> detectWindowLang's answer
    std::unordered_map<std::string, Cld2Unit> units;           // script byte + sentence bytes -> CLD2's answer
    std::unordered_map<std::string, double> hinted;            // language + sentence bytes -> cld2HintedScore
};
static const size_t kCld2CacheMax = 256;
// CLD2 READS ONLY WELL-FORMED UTF-8, AND A U+0000 IS NOT (2026-10-07). Found by
// tools/pgo: CLD2's UTF8GenericProperty* step through a state table assuming
// valid input (utf8statetable.h: "assumed to be valid"). An illegal lead or
// second byte answers the table's error state 32768, and the next lookup is
// Tbl_0[32768 << 6] -- 4 MB past a 32 KB table. JNI's modified UTF-8 spells
// U+0000 as C0 80 (jstringToStd, utf16to8), so a text holding one sent CLD2
// into that read: garbage on one memory layout, SIGSEGV on another (it crashed
// the NDK-built static driver), and a crash here kills the TTS service.
// Each byte that does not begin or continue a well-formed sequence becomes a
// space, so the LENGTH is unchanged and every offset into the text still
// holds; C0 80 becomes two spaces, which is what a U+0000 is to a language
// detector anyway. Surrogates (ED A0..BF), which ART writes for a lone one,
// stay: the table has rows for them (probed: in range). Returns `in` itself
// when nothing needed changing, which is every ordinary text.
static const char* cld2Bytes(const char* in, int n, std::string& scratch){
    auto cont = [&](int at){ return at < n && ((unsigned char)in[at] & 0xC0) == 0x80; };
    bool copied = false;
    for(int i = 0; i < n;){
        unsigned char c = (unsigned char)in[i];
        int len = 0;
        if(c < 0x80) len = 1;
        else if(c >= 0xC2 && c <= 0xDF) len = cont(i + 1) ? 2 : 0;
        else if(c >= 0xE0 && c <= 0xEF){
            unsigned char d = i + 1 < n ? (unsigned char)in[i + 1] : 0;
            bool ok2 = c == 0xE0 ? (d >= 0xA0 && d <= 0xBF) : (d >= 0x80 && d <= 0xBF);
            len = ok2 && cont(i + 2) ? 3 : 0;
        } else if(c >= 0xF0 && c <= 0xF4){
            unsigned char d = i + 1 < n ? (unsigned char)in[i + 1] : 0;
            bool ok2 = c == 0xF0 ? (d >= 0x90 && d <= 0xBF) : c == 0xF4 ? (d >= 0x80 && d <= 0x8F) : (d >= 0x80 && d <= 0xBF);
            len = ok2 && cont(i + 2) && cont(i + 3) ? 4 : 0;
        }
        if(len){ i += len; continue; }
        if(!copied){ scratch.assign(in, (size_t)n); in = scratch.data(); copied = true; }
        scratch[(size_t)i] = ' ';
        i++;
    }
    return in;
}
static Cld2Cache& cld2Cache(){ static thread_local Cld2Cache cache; return cache; }
static std::string detectWindowLangUncached(const std::string& utf8Text);
static std::string detectWindowLang(const std::string& utf8Text){
    Cld2Cache& cache = cld2Cache();
    auto hit = cache.windows.find(utf8Text);
    if(hit != cache.windows.end()) return hit->second;
    std::string answer = detectWindowLangUncached(utf8Text);
    if(cache.windows.size() >= kCld2CacheMax) cache.windows.clear();
    cache.windows.emplace(utf8Text, answer);
    return answer;
}
static std::string detectWindowLangUncached(const std::string& utf8Text){
    // getLanguage (0x6523c8), which is what clsCLD2.d calls per 64-character
    // window. It passes no content-language hint, an EMPTY tld hint rather than
    // a null one, encoding_hint 0 (ISO_8859_1, not UNKNOWN_ENCODING), and
    // is_plain_text from CLD2::FLAGS_plain -- a flag nothing in the app ever
    // sets, so false.
    CLD2::CLDHints hints = {nullptr, "", 0, CLD2::UNKNOWN_LANGUAGE};
    CLD2::Language lang3[3]; int percent3[3]; double score3[3];
    int textBytes=0; bool reliable=false;
    std::string clean;
    const char* bytes = cld2Bytes(utf8Text.c_str(), (int)utf8Text.size(), clean);
    CLD2::DetectLanguageSummaryV2(bytes, (int)utf8Text.size(), false, &hints,
                                  true, 0x4000, CLD2::UNKNOWN_LANGUAGE,
                                  lang3, percent3, score3, nullptr, &textBytes, &reliable);
    if(!reliable) return "UNKNOWN";
    const char* code = CLD2::LanguageCode(lang3[0]);
    return code ? std::string(code) : "UNKNOWN";
}

// ==========================================================================
//  LANGUAGE HINTS              libcld2.so setLanguageHints 0x653588
//  setLanguageHints does more than remember the list: it derives two per-script
//  tables that steer CLD2. The hint survives only where exactly one enabled
//  language uses that script; the fallback is the first one that does.
// ==========================================================================
static std::mutex languageHintMutex;
// AutoTTS's native setLanguageHints (0x653588) keeps the codes lowercased and
// at most 64 of them, and then derives two per-script tables that
// getLanguageSpans steers CLD2 with. Both are 40 entries -- the script codes it
// dispatches on stop at 39 -- and both start as UNKNOWN_LANGUAGE.
static const int kScriptHintSlots = 40;
// ONE IMMUTABLE SNAPSHOT (owner, 2026-10-01). The list, the codes and the two
// tables used to be separate statics behind languageHintMutex, and the span
// detector took that mutex three to five times PER SPAN -- one of them copying
// the whole code vector -- to read them. setLanguageHints now builds a new
// HintState and swaps the pointer; nothing changes a HintState after that, so
// a reader takes the mutex once, keeps a refcounted pointer, and reads freely.
struct HintState {
    std::string list;                         // the comma list, = languageHintList
    std::vector<std::string> codes;           // = languageHintCodes
    int hint[kScriptHintSlots];               // = scriptLanguageHint
    int fallback[kScriptHintSlots];           // = scriptLanguageFallback
};
typedef std::shared_ptr<const HintState> HintStatePtr;
static HintStatePtr emptyHintState(){
    std::shared_ptr<HintState> state = std::make_shared<HintState>();
    for(int slot=0; slot<kScriptHintSlots; slot++){ state->hint[slot] = 0; state->fallback[slot] = 0; }
    return state;
}
static HintStatePtr g_hintState = emptyHintState();
static HintStatePtr currentHintState(){
    std::lock_guard<std::mutex> lock(languageHintMutex);
    return g_hintState;
}
// The static table at 0x62f924: 48 {script, candidate language} pairs, in file
// order, because the order is what decides which candidate becomes the
// fallback. Only the six scripts CLD2 is ever asked about appear.
static const struct { int script; CLD2::Language lang; } kScriptLangPairs[48] = {
    { 3, CLD2::ARABIC},   { 3, CLD2::PERSIAN},    { 3, CLD2::URDU},
    { 3, CLD2::PASHTO},   { 3, CLD2::SINDHI},
    { 2, CLD2::RUSSIAN},  { 2, CLD2::UKRAINIAN},  { 2, CLD2::BULGARIAN},
    { 2, CLD2::SERBIAN},  { 2, CLD2::MACEDONIAN}, { 2, CLD2::BELARUSIAN},
    { 2, CLD2::MONGOLIAN},{ 2, CLD2::TAJIK},      { 2, CLD2::KAZAKH},
    { 2, CLD2::KYRGYZ},
    { 4, CLD2::HINDI},    { 4, CLD2::MARATHI},    { 4, CLD2::NEPALI},
    { 4, CLD2::SANSKRIT},
    { 6, CLD2::BENGALI},  { 6, CLD2::ASSAMESE},
    { 5, CLD2::CHINESE},  { 5, CLD2::CHINESE_T},  { 5, CLD2::JAPANESE},
    { 1, CLD2::ENGLISH},  { 1, CLD2::SPANISH},    { 1, CLD2::FRENCH},
    { 1, CLD2::PORTUGUESE},{ 1, CLD2::GERMAN},    { 1, CLD2::ITALIAN},
    { 1, CLD2::VIETNAMESE},{ 1, CLD2::INDONESIAN},{ 1, CLD2::TURKISH},
    { 1, CLD2::DUTCH},    { 1, CLD2::POLISH},     { 1, CLD2::ROMANIAN},
    { 1, CLD2::CZECH},    { 1, CLD2::HUNGARIAN},  { 1, CLD2::SWEDISH},
    { 1, CLD2::DANISH},   { 1, CLD2::NORWEGIAN},  { 1, CLD2::FINNISH},
    { 1, CLD2::SLOVAK},   { 1, CLD2::CROATIAN},   { 1, CLD2::MALAY},
    { 1, CLD2::TAGALOG},  { 1, CLD2::SWAHILI},    { 1, CLD2::AFRIKAANS}
};
// This is the second half of setLanguageHints, run on a HintState nobody else
// can see yet.
static void rebuildScriptLanguageTables(HintState& state){
    const std::vector<std::string>& languageHintCodes = state.codes;
    int* scriptLanguageHint = state.hint;
    int* scriptLanguageFallback = state.fallback;
    for(int slot=0; slot<kScriptHintSlots; slot++){
        scriptLanguageHint[slot] = CLD2::UNKNOWN_LANGUAGE;
        scriptLanguageFallback[slot] = CLD2::UNKNOWN_LANGUAGE;
    }
    if(languageHintCodes.empty()) return;
    int matched[kScriptHintSlots];
    for(int slot=0; slot<kScriptHintSlots; slot++) matched[slot] = 0;
    for(int pair=0; pair<48; pair++){
        const char* code = CLD2::LanguageCode(kScriptLangPairs[pair].lang);
        if(!code) continue;
        bool hinted = false;
        for(size_t at=0; at<languageHintCodes.size(); at++){
            if(languageHintCodes[at] == code){ hinted = true; break; }
        }
        if(!hinted) continue;
        int slot = kScriptLangPairs[pair].script;
        if(slot < 0 || slot >= kScriptHintSlots) continue;
        scriptLanguageHint[slot] = (int)kScriptLangPairs[pair].lang;
        matched[slot]++;
        if(scriptLanguageFallback[slot] == CLD2::UNKNOWN_LANGUAGE)
            scriptLanguageFallback[slot] = (int)kScriptLangPairs[pair].lang;
    }
    // The language hint is kept only where exactly one enabled language uses
    // that script; anywhere else it goes back to UNKNOWN.
    for(int slot=0; slot<kScriptHintSlots; slot++)
        if(matched[slot] != 1) scriptLanguageHint[slot] = CLD2::UNKNOWN_LANGUAGE;
}
static std::string currentLanguageHints(){
    return currentHintState()->list;
}
static int scriptLanguageHintOf(const HintState& state, int script){
    if(script < 0 || script >= kScriptHintSlots) return CLD2::UNKNOWN_LANGUAGE;
    return state.hint[script];
}
static int scriptLanguageFallbackOf(const HintState& state, int script){
    if(script < 0 || script >= kScriptHintSlots) return CLD2::UNKNOWN_LANGUAGE;
    return state.fallback[script];
}

// ==========================================================================
//  JNI: the remaining entry points
// ==========================================================================
extern "C" JNIEXPORT void JNICALL
Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setLanguageHints(JNIEnv* env, jclass, jobjectArray jLangs){
    std::vector<std::string> codes;
    if(jLangs){
        jsize count = env->GetArrayLength(jLangs);
        for(jsize i=0;i<count && codes.size()<64;i++){
            jstring jLang = (jstring)env->GetObjectArrayElement(jLangs, i);
            if(!jLang) continue;
            std::string langC;
            if(!jstringToStd(env, jLang, langC)){ env->DeleteLocalRef(jLang); return; }   // exception pending
            {
                // 0x6535f4: `sub x8, x0, #0x8 / cmn x8, #0x7 / b.lo <skip>`,
                // i.e. a code is kept only when 1 <= strlen <= 7 -- it has to
                // fit an 8-byte slot with its NUL. A longer one is SKIPPED, not
                // truncated. Then each byte is copied with A-Z folded to
                // lower case, and the loop stops once 64 have been kept
                // (0x65373c: `cmp w8, #0x40 / b.lt <continue>`).
                std::string one(langC);
                if(one.size() >= 1 && one.size() <= 7){
                    for(size_t at=0; at<one.size(); at++)
                        if(one[at] >= 'A' && one[at] <= 'Z') one[at] = (char)(one[at] | 0x20);
                    codes.push_back(one);
                }
            }
            env->DeleteLocalRef(jLang);
        }
    }
    // The comma list is what the hint tables are derived from, so it is
    // built from the SAME accepted codes rather than from the raw array: the
    // two detectors have to be steered by one list, or the switch changes more
    // than which detector runs.
    std::string joined;
    for(size_t at=0; at<codes.size(); at++){ if(at) joined += ","; joined += codes[at]; }
    std::shared_ptr<HintState> state = std::make_shared<HintState>();
    state->list = joined;
    state->codes = codes;
    rebuildScriptLanguageTables(*state);
    std::lock_guard<std::mutex> lock(languageHintMutex);
    g_hintState = std::move(state);
}
// Answers false on an allocation failure rather than inserting a std::string
// built from a null pointer -- see jstringToStd. setDetectSets runs this over
// the whole enabled-language array once per utterance, so it is the hottest of
// the array readers.
static bool jStringArrayToSet(JNIEnv* env, jobjectArray arr, std::unordered_set<std::string>& out){
    out.clear();
    if(!arr) return true;
    jsize count = env->GetArrayLength(arr);
    for(jsize i=0;i<count;i++){
        jstring elem=(jstring)env->GetObjectArrayElement(arr,i);
        if(!elem) continue;
        std::string one;
        if(!jstringToStd(env, elem, one)){ env->DeleteLocalRef(elem); return false; }
        out.insert(one);
        env->DeleteLocalRef(elem);
    }
    return true;
}
extern "C" JNIEXPORT void JNICALL
Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setIsoMap(JNIEnv* env, jclass, jobjectArray jIso2, jobjectArray jIso3){
    if(!jIso2||!jIso3) return;
    jsize iso2Count=env->GetArrayLength(jIso2); jsize iso3Count=env->GetArrayLength(jIso3);
    if(iso3Count<iso2Count) iso2Count=iso3Count;
    // BUILT BESIDE, SWAPPED IN WHOLE (2026-12-23): a caller that returns early on a pending OOM must not
    // leave a half-filled map behind, and a reader must never see one. The copy of the current map is taken
    // under the lock; the loop then fills the new map with no lock held, so two callers build two maps and
    // the last swap wins with a complete one either way.
    auto next = std::make_shared<std::unordered_map<std::string,std::string>>();
    { std::lock_guard<std::mutex> lock(g_iso2to3Mutex); if(g_iso2to3) *next = *g_iso2to3; }
    for(jsize i=0;i<iso2Count;i++){
        jstring jIso2Element=(jstring)env->GetObjectArrayElement(jIso2,i);
        jstring jIso3Element=(jstring)env->GetObjectArrayElement(jIso3,i);
        if(jIso2Element&&jIso3Element){
            std::string iso2Text, iso3Text;
            if(!jstringToStd(env,jIso2Element,iso2Text) || !jstringToStd(env,jIso3Element,iso3Text)){
                env->DeleteLocalRef(jIso2Element); env->DeleteLocalRef(jIso3Element);
                return;                                    // OOM pending
            }
            (*next)[iso2Text]=iso3Text;
        }
        if(jIso2Element) env->DeleteLocalRef(jIso2Element); if(jIso3Element) env->DeleteLocalRef(jIso3Element);
    }
    { std::lock_guard<std::mutex> lock(g_iso2to3Mutex); g_iso2to3 = next; }
}
extern "C" JNIEXPORT void JNICALL
Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setDetectSets(JNIEnv* env, jclass, jobjectArray jDetectOk, jobjectArray jEnabled){
    std::unordered_set<std::string> ok, enabled;
    // Both or neither: a half-read pair would leave the detector filtering
    // against a set that does not match the language list it came from.
    if(!jStringArrayToSet(env, jDetectOk, ok)) return;
    if(!jStringArrayToSet(env, jEnabled, enabled)) return;
    LangSetPtr okPtr = std::make_shared<const std::unordered_set<std::string>>(std::move(ok));
    LangSetPtr enabledPtr = std::make_shared<const std::unordered_set<std::string>>(std::move(enabled));
    std::lock_guard<std::mutex> lock(detectSetMutex);
    detectOkIso3Set = std::move(okPtr);
    enabledLangSet = std::move(enabledPtr);
}
// clsCLD2.d's windowed detect over UTF-16 text, with no JNI in it: 64-unit
// windows, the first reliable answer that is an enabled language (or any
// answer with advanced detection disabled), else the script family of the
// window's first letter, else the whole text's. Answers the language, or
// "UNKNOWN". logBuf, when set, collects the [CLD2] lines.
static std::string detectWindowed(const jchar* chars, int textLen,
        const std::string& latinFallback, const std::string& nonLatinFallback,
        bool disableAdvanced, std::string* logBuf){
    LangSetPtr okPtr, enabledPtr;
    { std::lock_guard<std::mutex> lock(detectSetMutex); okPtr = detectOkIso3Set; enabledPtr = enabledLangSet; }
    const std::unordered_set<std::string>& okIso3 = *okPtr;
    const std::unordered_set<std::string>& enabled = *enabledPtr;
    std::string result = "UNKNOWN"; bool done=false;
    int winStart=0;
    while(winStart<textLen && !done){
        int windowEndRaw=winStart+64; int windowEnd = windowEndRaw<textLen?windowEndRaw:textLen;
        std::string windowUtf8 = utf16to8(chars+winStart, windowEnd-winStart);
        if(logBuf){
            int snippetLen = (windowEnd-winStart)<30?(windowEnd-winStart):30;
            char nbuf[32]; snprintf(nbuf,sizeof(nbuf),"%d",windowEnd-winStart);
            *logBuf += std::string("[CLD2] cld2DetectWindow windowLen=")+nbuf+" latFall="+latinFallback+" nonLatFall="+nonLatinFallback+" isDisableAdv="+(disableAdvanced?"true":"false")+" snip='"+utf16to8(chars+winStart,snippetLen)+"'\n";
        }
        std::string detectedLang = detectWindowLang(windowUtf8);
        if(logBuf) *logBuf += std::string("[CLD2] cld2DetectWindow rawOut='")+(detectedLang.empty()?"UNKNOWN":detectedLang)+"|"+windowUtf8+"' → result="+(detectedLang.empty()?"null":detectedLang)+"\n";
        if(!detectedLang.empty() && detectedLang!="UNKNOWN"){
            if(disableAdvanced){ result=detectedLang; done=true; break; }
            if(okIso3.count(toIso3(detectedLang))){ result=detectedLang; done=true; break; }
            int windowFirstCp = firstValidCodePointU16(chars+winStart, windowEnd-winStart);
            if(windowFirstCp!=-1){
                std::string scriptLang = scriptLangForCpFiltered(windowFirstCp, enabled, okIso3, logBuf);
                if(!scriptLang.empty()){ result=scriptLang; done=true; break; }
            }
        }
        winStart=windowEndRaw;
    }
    if(!done && !disableAdvanced){
        int firstCp = firstValidCodePointU16(chars, textLen);
        if(firstCp!=-1){
            std::string scriptLang = scriptLangForCpFiltered(firstCp, enabled, okIso3, logBuf);
            if(!scriptLang.empty()) result=scriptLang;
        }
    }
    return result;
}
static bool isUnknownWord(const std::string& s){
    static const char* w = "unknown";
    if(s.size() != 7) return false;
    for(size_t k=0;k<7;k++){ char c=s[k]; if(c>='A'&&c<='Z') c=(char)(c-'A'+'a'); if(c!=w[k]) return false; }
    return true;
}
// ==========================================================================
//  JNI: detectWindowOrSpans    clsCLD2.d, then clsCLD2.f's input, ONE crossing
//  (owner, 2026-10-01). Auto and Google mode ask the windowed detector first
//  and, only when it answers unknown, the aggregate detector -- which needs the
//  fold and the spans of the same text. Element 0 is the windowed answer, a
//  \x01, then the log lines; when that answer is unknown, the fold and the
//  lang / latin / text triples follow, exactly what nativeFoldAndDetect answers
//  for the same text. Any other answer is a one-element array.
// ==========================================================================
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_detectWindowOrSpans(
    JNIEnv* env, jclass, jstring jText, jstring jLat, jstring jNonLat,
    jboolean jDisableAdv, jboolean jWantLog, jboolean jSingleStops)
{
    jclass stringClass = stringClassRef(env);
    if(!stringClass) return nullptr;
    std::string latinFallback, nonLatinFallback;
    if(!jstringToStd(env, jLat, latinFallback) || !jstringToStd(env, jNonLat, nonLatinFallback)) return nullptr;
    std::string log; std::string* logBuf = (jWantLog==JNI_TRUE) ? &log : nullptr;
    std::string result = "UNKNOWN";
    std::vector<jchar> units(1);
    int textLen = 0;
    if(jText){
        textLen = (int)env->GetStringLength(jText);
        // GetStringRegion into OUR buffer: nothing to release, no OOM-null.
        units.resize((size_t)textLen + 1);
        if(textLen > 0) env->GetStringRegion(jText, 0, textLen, units.data());
        if(env->ExceptionCheck()) return nullptr;
        result = detectWindowed(units.data(), textLen, latinFallback, nonLatinFallback, jDisableAdv==JNI_TRUE, logBuf);
    }
    std::vector<std::string> flat;
    flat.push_back(result + "\x01" + log);
    if(isUnknownWord(result)){
        // The fold reads the text the way nativeFoldAndDetect does, so the two
        // carriers cannot disagree. It is made from the UTF-16 units already
        // read (owner, 2026-10-01) rather than read from Java a second time:
        // utf16to8 writes exactly ART's modified UTF-8 -- a pair as 4 bytes, a
        // lone surrogate as 3, U+0000 as C0 80 -- which is what
        // GetStringUTFRegion (jstringToStd) answers.
        std::string text = utf16to8(units.data(), textLen);
        std::vector<std::string> spans = foldAndSpansFlat(text, jSingleStops == JNI_TRUE);
        flat.insert(flat.end(), std::make_move_iterator(spans.begin()), std::make_move_iterator(spans.end()));
    }
    return toJavaStringArray(env, stringClass, flat);
}
// ==========================================================================
//  JNI: nativeFoldAndDetect    libcld2.so getLanguageSpans 0x65392c
//  Script 0 -- a run with nothing classified: digits, punctuation, spaces,
//  emoji -- answers "un" with latin = TRUE and never reaches a detector. That
//  is why a bare number is read in the LATIN preferred language.
// ==========================================================================
// THE SPAN WALK, IN THREE STEPS (2026-11-03), with no JNI in any of them:
// scanScriptRuns cuts a text into runs of one script slot -- libcld2's
// getLanguageSpans walk, unchanged; nameSpanTexts gives every run its language;
// spanTriples merges and flattens the named runs the way nativeFoldAndDetect
// carries them (lang, latin flag, text triples). A script that one enabled
// language writes, or none, or that one language is read in, is named run by
// run exactly as before (nameRunAlone). A script two or more enabled languages
// write -- Hindi and Marathi, Urdu and Arabic -- is named SENTENCE BY SENTENCE
// over the whole utterance (nameSharedSentences, below).
struct ScriptRun { int offset; int bytes; int script; };
// A text whose runs are named: `named` false for one that only lies between
// others (a number or punctuation chunk of processDirect), read only for its
// sentence ends; `pieces` per run: where each piece of it ends, and its language.
struct SpanText {
    const std::string* text = nullptr;
    bool named = false;
    std::vector<ScriptRun> runs;
    std::vector<std::vector<std::pair<int, std::string>>> pieces;
};
static const char* const SCRIPT_FIXED_LANG[19] = {
    "el", "hy", "iw", "ka", "pa", "gu", "or", "ta", "te", "kn",
    "ml", "si", "th", "lo", "bo", "my", "km", "am", "ko"
};

// getLanguageSpans' walk: the runs of one script slot, in order. A neutral
// character (a digit, punctuation, a space) stays with the run it is in.
static void scanScriptRuns(const std::string& text, std::vector<ScriptRun>& runs){
    const int textLen = (int)text.size();
    auto emit = [&](int start, int len, int script) {
        if (len < 1) return;
        if (start < 0 || start + len > textLen) return;
        runs.push_back({start, len, script});
    };
    int spanStart = 0, curScript = 0, i = 0;
    while (i < textLen) {
        signed char signedByte = (signed char)text[i];
        if (signedByte >= 0) {
            int folded = ((int)(unsigned char)text[i]) & 0x5F;
            if (folded < 0x41 || folded > 0x5A) { i++; continue; }
            if (curScript >= 2) { emit(spanStart, i - spanStart, curScript); spanStart = i; }
            curScript = 1;
            i++;
            continue;
        }
        int codePoint, cpLen;
        const unsigned char* bytes = (const unsigned char*)text.data() + i;
        int availableBytes = textLen - i;
        if (availableBytes >= 2 && (bytes[0] & 0xE0) == 0xC0 && (bytes[1] & 0xC0) == 0x80) {
            codePoint = ((bytes[0] & 0x1F) << 6) | (bytes[1] & 0x3F); cpLen = 2;
        } else if (availableBytes >= 3 && (bytes[0] & 0xF0) == 0xE0 && (bytes[1] & 0xC0) == 0x80 && (bytes[2] & 0xC0) == 0x80) {
            codePoint = ((bytes[0] & 0x0F) << 12) | ((bytes[1] & 0x3F) << 6) | (bytes[2] & 0x3F); cpLen = 3;
        } else if (availableBytes >= 4 && (bytes[0] & 0xF8) == 0xF0 && (bytes[1] & 0xC0) == 0x80 && (bytes[2] & 0xC0) == 0x80 && (bytes[3] & 0xC0) == 0x80) {
            codePoint = ((bytes[0] & 0x07) << 18) | ((bytes[1] & 0x3F) << 12) | ((bytes[2] & 0x3F) << 6) | (bytes[3] & 0x3F); cpLen = 4;
        } else {
            codePoint = 0xFFFD; cpLen = 1;
        }
        int stringClass = spanScriptSlot(codePoint);
        if (stringClass < 0) stringClass = curScript;
        else if (curScript != 0 && stringClass != curScript) { emit(spanStart, i - spanStart, curScript); spanStart = i; }
        i += cpLen;
        curScript = stringClass;
    }
    emit(spanStart, textLen - spanStart, curScript);
}

// What a run is read in when its script is not one two or more enabled
// languages share: the run alone decides, as it always has.
static std::string nameRunAlone(const std::string& text, const ScriptRun& run, const HintStatePtr& hintState){
    const std::vector<std::string>& hintCodes = hintState->codes;
    const int script = run.script, start = run.offset, len = run.bytes;
    // getLanguageSpans dispatches on the script through a 26-entry jump
    // table (0x62f8f0; `cmp w3, #0x19 / b.hi` sends anything above 25 to
    // CLD2), and script 0 -- nothing classified, i.e. a run made only of
    // digits, ASCII punctuation, spaces or emoji -- has a case of its own:
    //
    //     653ef0: mov  w20, #0x1        ; latin = TRUE
    //     653ef8: adrp x19, <"un">      ; language = "un"
    //     653f08: b.lt 0x6544c0         ; one past the cset below
    //     6544b8: cmp  w3, #0x1
    //     6544bc: cset w20, eq          ; latin = (script == 1)
    //
    // so it never reaches CLD2 and never reaches that cset. It matters
    // because the caller resolves such a span with `run.b ? P : Q`: AutoTTS
    // speaks a bare number, a bare punctuation run or a bare emoji with the
    // LATIN preferred language. Detecting it and leaving latin false sent it
    // to the NON-Latin one instead -- a different voice for every standalone
    // number a screen reader announces.
    //
    // Script 0 can only be the single final span of a text in which nothing
    // was classified: the two mid-text emits fire on `curScript >= 2` and on
    // `curScript != 0 && stringClass != curScript`, and neither can pass 0.
    unsigned scriptIdx = (unsigned)(script - 7);
    if (script == 0) {
        // ...but "un" is only where case 0 STARTS. It then consults the
        // LATIN fallback, hard-coded to slot 1 of the same table the CLD2
        // path uses:
        //
        //     653f00: ldr  w8, [x8, #0x2b4]   ; hint count
        //     653f04: cmp  w8, #0x1
        //     653f08: b.lt 0x6544c0           ; no hints -> keep "un"
        //     653f10: ldr  w0, [x8, #0x564]   ; scriptLanguageFallback[1]
        //     653f14: cmp  w0, #0x1a          ; UNKNOWN_LANGUAGE
        //     653f18: b.eq 0x6544c0           ; none -> keep "un"
        //     653f34: bl   CLD2::LanguageCode
        //     653f50: mov  x19, x0            ; language = that code
        //
        // so a run of nothing but digits, punctuation, spaces or emoji is
        // named after the first enabled Latin language rather than left
        // undetermined -- and latin stays true either way.
        std::string lang = "un";
        if(!hintCodes.empty()){
            const int latinFallback = scriptLanguageFallbackOf(*hintState, 1);
            if(latinFallback != CLD2::UNKNOWN_LANGUAGE){
                const char* latinFallbackCode = CLD2::LanguageCode((CLD2::Language)latinFallback);
                if(latinFallbackCode) lang = latinFallbackCode;
            }
        }
        return lang;
    }
    if (scriptIdx < 19) return SCRIPT_FIXED_LANG[scriptIdx];
    if (script >= EV_FIXED_SLOT_FIRST && script < EV_FIXED_SLOT_FIRST + EV_FIXED_SLOT_COUNT) {
        // A living script no slot above names (owner, 2026-10-16): CLD2 has no
        // model for Ol Chiki, Meetei Mayek, Javanese, Tifinagh ... and answered
        // "un" or "xx-Olck", so the span never reached that language's voice.
        // Decided by the script, like SCRIPT_FIXED_LANG; the language is
        // CLDR's likely one (unicode_tables.h, generated).
        return kUniFixedSlotLang[script - EV_FIXED_SLOT_FIRST];
    }
    int detectBytes = len;
    if (detectBytes > 1024) {
        detectBytes = 1024;
        while (detectBytes > 0 && ((unsigned char)text[start + detectBytes] & 0xC0) == 0x80) detectBytes--;
    }
    // What follows depends on the script, these bytes and the hint state, and
    // nothing else: answered from the cache when it can be.
    Cld2Cache& cache = cld2Cache();
    if(cache.spanHints != hintState){ cache.spans.clear(); cache.units.clear(); cache.hinted.clear(); cache.spanHints = hintState; }
    std::string cacheKey;
    cacheKey.reserve((size_t)detectBytes + 1);
    cacheKey += (char)script;
    cacheKey.append(text, (size_t)start, (size_t)detectBytes);
    auto cached = cache.spans.find(cacheKey);
    if(cached != cache.spans.end()) return cached->second;
    // What these two do -- keep an answer only if the user has that language
    // enabled, and otherwise fall back to the one language this script
    // implies -- is what decides the voice for the span, more often than the
    // detector itself does.
    auto isHinted = [&](const std::string& candidate) -> bool {
        if(candidate.empty()) return false;
        for(size_t at=0; at<hintCodes.size(); at++)
            if(hintCodes[at] == candidate) return true;
        return false;
    };
    auto scriptFallbackCode = [&]() -> std::string {
        const int fallback = scriptLanguageFallbackOf(*hintState, script);
        if(fallback == CLD2::UNKNOWN_LANGUAGE) return "";
        const char* fallbackCode = CLD2::LanguageCode((CLD2::Language)fallback);
        return fallbackCode ? std::string(fallbackCode) : std::string();
    };
    // AutoTTS passes NO content-language hint here. What it passes is the
    // per-script language hint setLanguageHints derived, and it then filters
    // the answer against the hint list -- see 0x65400c (the two NULL
    // pointers), 0x654030 (the table read) and 0x654098 onwards (the filter).
    const int scriptHint = scriptLanguageHintOf(*hintState, script);
    CLD2::CLDHints hints = {nullptr, nullptr, CLD2::UNKNOWN_ENCODING,
                            hintCodes.empty() ? CLD2::UNKNOWN_LANGUAGE
                                              : (CLD2::Language)scriptHint};
    CLD2::Language lang3[3]; int percent3[3]; double score3[3];
    int textBytes = 0; bool reliable = false;
    std::string clean;
    const char* bytes = cld2Bytes(text.c_str() + start, detectBytes, clean);
    CLD2::Language cldLang = CLD2::ExtDetectLanguageSummary(bytes, detectBytes, true, &hints, 0x4000,
                               lang3, percent3, score3, nullptr, &textBytes, &reliable);
    const char* code = CLD2::LanguageCode(cldLang);
    std::string lang = code ? std::string(code) : "un";
    if(!hintCodes.empty() && !isHinted(lang)){
        bool picked = false;
        // lang3[0], [1] then [2] -- the compiler unrolled the loop into three
        // identical blocks at 0x654190, 0x6542ac and 0x654380. Rank 0 is NOT a
        // repeat of the summary above it: CalcSummaryLang returns
        // language3[active_slot[1]] when it decides the top answer is English
        // or FIGS boilerplate, and UNKNOWN_LANGUAGE when the top language
        // covers too little of the text. Each rank counts only when it is a
        // real language and covers at least one percent of the text.
        for(int rank=0; rank<3 && !picked; rank++){
            if(lang3[rank] == CLD2::UNKNOWN_LANGUAGE) continue;
            if(percent3[rank] < 1) continue;
            const char* other = CLD2::LanguageCode(lang3[rank]);
            if(!other) continue;
            if(!isHinted(other)) continue;
            lang = other;
            picked = true;
        }
        if(!picked){
            const std::string fallbackCode = scriptFallbackCode();
            if(!fallbackCode.empty()) lang = fallbackCode;
        }
    }
    if(cache.spans.size() >= kCld2CacheMax) cache.spans.clear();
    cache.spans.emplace(std::move(cacheKey), lang);
    return lang;
}

// ==========================================================================
//  A SCRIPT TWO OR MORE ENABLED LANGUAGES WRITE, SENTENCE BY SENTENCE
//  (owner, 2026-11-03: "Arabic wala Shabd Urdu wala TTS per Chala Jata Hai ...
//  chunking mein problem hai ... uski Jagah per Kuchh smooth wala Kuchh Dekho
//  Jo Sahi tarike se kam Karen")
//
//  Build 981 named a script's whole run at once, so a message holding an Urdu
//  sentence and an Arabic one -- or a Hindi one and a Marathi one -- was read
//  by ONE voice: measured over the language suite's held-out texts, the two
//  languages of such a pair were both right 0 to 1.3% of the time. The builds
//  after it decided every WORD on its own, and the voice could change in the
//  middle of a sentence on one word's guess. This is the middle: the SENTENCE
//  is the unit. Each sentence of the script is named as a whole and keeps
//  one voice from its first word to its last; the voice can change only where
//  a sentence ends -- or where a word's own LETTERS say it is another
//  language (an Arabic quotation inside an Urdu sentence), never on a guess.
//
//  How one sentence is named, strongest evidence first:
//    1. its letters (CLDR's exemplar characters, unicode_tables.h): a letter
//       one enabled language writes and another never does settles it --
//       "ٹ ڈ ڑ ں ے ہ ک ی" are Urdu's and never Arabic's, "ة ي ك ى" Arabic's and
//       never Urdu's, the danda "।" is Hindi's and never Marathi's, "ळ ॲ" and
//       "ॅ" on a consonant Marathi's and never Hindi's (TEXT_NEVER) -- unless
//       the only such letters are ones another keyboard types (ي ك for ی ک) and
//       CLD2 reliably names the language they ruled out (kKeyboardWords);
//    2. CLD2 on the sentence's whole text, when CLD2 names first a language
//       its letters allow, calls itself reliable, and the sentence has
//       enough lettered words to judge by (kSureWords); a sentence CLD2 calls
//       Hindi that reads nearly as well as Marathi or Nepali is that language,
//       but not sure (kCloseScoreLog);
//    3. otherwise the language the script was last read in -- set by the
//       last sure sentence, this utterance or one before it (a short label
//       after a Marathi page is Marathi);
//    4. otherwise CLD2's best guess, then the script's first enabled
//       language.
//  A word of the script standing alone among another script's words (a
//  guest: "اخلاق" inside a Hindi sentence) is a text of its own, named by
//  its letters and by CLD2, never by the context.
// ==========================================================================
// A language code -- an enabled one, or CLD2's -- spelled one way, the way
// unicode_tables.h's lists spell it: "he"/"iw", "tl"/"fil", "jw"/"jv",
// "nb"/"nn"/"no", "in"/"id", "ji"/"yi", "zh-Hant"/"zh", "sr-ME"/"sr".
static std::string canonicalLanguage(const std::string& c){
    if(c == "he") return "iw";
    if(c == "tl") return "fil";
    if(c == "jw") return "jv";
    if(c == "nb" || c == "nn") return "no";
    if(c == "in") return "id";
    if(c == "ji") return "yi";
    if(c == "zh-Hant") return "zh";
    if(c == "sr-ME") return "sr";
    return c;
}
// The script slot a language writes: 1..6 for the scripts languages share
// (kUniSharedLangs: Latin, Cyrillic, Arabic, Devanagari, Han and kana,
// Bengali), 7..25 for a script one language is read in, -1 otherwise.
static int languageSlot(const std::string& code){
    const std::string c = canonicalLanguage(code);
    for(const UniSharedLang& x : kUniSharedLangs) if(c == x.code) return x.slot;
    for(int i = 0; i < 19; i++) if(c == SCRIPT_FIXED_LANG[i]) return 7 + i;
    if(c == "yi") return 9;   // Yiddish: the Hebrew script
    return -1;
}
// The enabled codes that write script slot `slot`, one per language, in the
// order they were enabled.
static void slotLanguages(int slot, const std::vector<std::string>& enabled, std::vector<std::string>& out){
    out.clear();
    for(const std::string& code : enabled){
        const std::string c = canonicalLanguage(code);
        if(languageSlot(c) != slot) continue;
        bool seen = false;
        for(const std::string& x : out) seen |= canonicalLanguage(x) == c;
        if(!seen) out.push_back(code);
    }
}
static uint64_t allOf(size_t n){ return n >= 64 ? ~0ULL : ((1ULL << n) - 1); }
static bool allows(uint64_t allowed, size_t l){ return l < 64 && ((allowed >> l) & 1); }
static bool oneBit(uint64_t x){ return x && !(x & (x - 1)); }
static size_t firstBit(uint64_t x){ size_t l = 0; while(l < 64 && !((x >> l) & 1)) l++; return l; }
// The code points of bytes [0, len).
static void decodeAll(const char* bytes, size_t len, std::vector<int32_t>& out){
    out.clear();
    for(size_t i = 0; i < len;){
        const unsigned char c = (unsigned char)bytes[i];
        const size_t need = c < 0x80 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : (c & 0xF8) == 0xF0 ? 4 : 1;
        if(i + need > len){ out.push_back(0xFFFD); break; }
        int used = 0;
        out.push_back(utf8ToCodepoint((const unsigned char*)bytes + i, used));
        i += (size_t)(used > 0 ? used : 1);
    }
}
// The letters each language writes. For each of `langs` (the enabled
// languages of shared slot s): its bit in kUniLetterLangs<s> (-1 when CLDR has
// no letters for it), and whether no letter ever rules it out (`open`: CLDR
// has no locale for it, or no auxiliary letters, so it does not say which
// letters the language never writes).
struct LetterLang { int bit; bool open; };
static std::vector<LetterLang> letterLangs(int s, const std::vector<std::string>& langs){
    std::vector<LetterLang> info(langs.size(), LetterLang{-1, true});
    for(size_t l = 0; l < langs.size(); l++){
        const std::string c = canonicalLanguage(langs[l]);
        for(const UniSharedLang& x : kUniSharedLangs)
            if(x.slot == s && c == x.code){ info[l] = LetterLang{x.bit, x.open}; break; }
    }
    return info;
}
// A letter beside one sign that says nothing there (kUniJoinedNeutral):
// Bengali's ra as reph or ra-phala (beside the virama) looks like Assamese's,
// and Assamese text has it; Devanagari's candra e after aa ("अनलाॅक") is
// Hindi's other spelling of the candra o, not Marathi's candra e.
static bool joinedNeutral(int32_t cp, int32_t prev, int32_t next){
    for(const UniJoined& j : kUniJoinedNeutral)
        if(cp == j.letter && (prev == j.virama || next == j.virama)) return true;
    return false;
}
// Which of `langs` write every letter (and CLDR_MARKS mark) of bytes [0, len),
// as bits. A letter none of them writes, or a character the table has nothing
// for (most punctuation, digits, symbols), rules nothing out; an open language
// is never ruled out; 0 when two letters rule each other out.
// `lettersOnly`: a word's own letters and marks alone, not the punctuation
// around them -- a sentence's "۔" after an Arabic quotation's last word is
// the Urdu sentence's, not that word's.
// THE SAME LETTER ON ANOTHER KEYBOARD (owner, 2026-11-04: "Arabic keyboard se
// type ki gayi Persian Arabic padhi jaati hai ... fix karna hai"). An Arabic
// keyboard types Persian's and Urdu's yeh ی and keheh ک as ي and ك (and the
// final yeh as ى); a Persian one types Arabic's ي ى ك as ی and ک. Persian and
// Urdu never write ي ك in their own spelling and Arabic never writes ی ک, so
// one such letter ruled the language out -- a Persian sentence typed on an
// Arabic keyboard was Arabic, whatever its words were. Each of these letters
// stands also for its counterpart where `fold` asks for it (see
// nameSharedSentences: only CLD2's own reading of the whole sentence may use
// that).
static int kbCounterparts(int32_t cp, int32_t out[2]){
    switch(cp){
        case 0x64A: case 0x649: out[0] = 0x6CC; return 1;          // ي ى -> ی
        case 0x6CC: out[0] = 0x64A; out[1] = 0x649; return 2;     // ی -> ي ى
        case 0x643: out[0] = 0x6A9; return 1;                     // ك -> ک
        case 0x6A9: out[0] = 0x643; return 1;                     // ک -> ك
    }
    return 0;
}
static uint64_t lettersAllow(int s, const char* bytes, size_t len, const std::vector<LetterLang>& info,
                             bool lettersOnly = false, bool fold = false){
    const size_t L = std::min<size_t>(info.size(), 64);
    uint64_t allowed = allOf(L), open = 0;
    for(size_t l = 0; l < L; l++) if(info[l].open) open |= 1ULL << l;
    std::vector<int32_t> cps;
    decodeAll(bytes, len, cps);
    for(size_t k = 0; k < cps.size(); k++){
        if(lettersOnly && !isLetterCodepoint(cps[k]) && !uniIn(kUniMark, cps[k])) continue;
        const int32_t prev = k ? cps[k - 1] : -1, next = k + 1 < cps.size() ? cps[k + 1] : -1;
        uint64_t writers = joinedNeutral(cps[k], prev, next) ? 0 : uniLetterLangs(s, (int)cps[k]);
        if(fold && s == 3 && writers){
            int32_t other[2];
            const int n = kbCounterparts(cps[k], other);
            for(int q = 0; q < n; q++) writers |= uniLetterLangs(s, (int)other[q]);
        }
        if(!writers) continue;
        uint64_t claim = 0;
        for(size_t l = 0; l < L; l++) if(info[l].bit >= 0 && ((writers >> info[l].bit) & 1)) claim |= 1ULL << l;
        if(claim) allowed &= claim | open;
    }
    return allowed;
}
// The marks that end a sentence: newline ! . ; ?, the Arabic semicolon,
// question mark and full stop (؛ ؟ ۔), the Devanagari danda and double danda
// (। ॥), the ideographic full stop and the fullwidth ! and ? (。！？).
static const uint32_t kSentenceEnd[] = {0xA, 0x21, 0x2E, 0x3B, 0x3F, 0x61B, 0x61F, 0x6D4, 0x964, 0x965,
                                        0x3002, 0xFF01, 0xFF1F};
static bool isSentenceEnd(uint32_t cp){
    for(uint32_t mark : kSentenceEnd) if(cp == mark) return true;
    return false;
}
// A word of a run: its bytes, whether a sentence end stands before its first
// letter or after its last, and whether it holds a letter at all.
struct RunWord { int start; int end; bool endBefore; bool endAfter; bool letters; int32_t lastEnd = 0; int32_t first = 0; };
// The words of bytes [from, to) of `text`: cut at whitespace, and after a
// sentence end that a letter follows with no space between ("ہے۔یہ"). A full
// stop between digits ("3.5") ends nothing: a digit after it takes that back.
static void runWords(const std::string& text, int from, int to, std::vector<RunWord>& out){
    out.clear();
    RunWord cur{-1, -1, false, false, false};
    auto close = [&](int at) {
        if(cur.start >= 0){ cur.end = at; out.push_back(cur); }
        cur = RunWord{-1, -1, false, false, false};
    };
    // lastEnd: the sentence end after the word's last letter; first: its first letter.
    for(int pos = from; pos < to;){
        int used = 0;
        const int cp = utf8ToCodepoint((const unsigned char*)text.data() + pos, used);
        if(used <= 0) used = 1;
        if(isJavaWhitespace(cp)){ close(pos); pos += used; continue; }
        const bool letter = isLetterCodepoint(cp);
        if(letter && cur.start >= 0 && cur.endAfter) close(pos);
        if(cur.start < 0) cur.start = pos;
        if(isSentenceEnd((uint32_t)cp)){
            if(!cur.letters) cur.endBefore = true;
            cur.endAfter = true;
            cur.lastEnd = cp;
        } else if(letter || isDecimalDigit(cp)){
            cur.endAfter = false;
            if(letter && !cur.letters) cur.first = cp;
            cur.letters = cur.letters || letter;
        }
        pos += used;
    }
    close(to);
}
// A letter of a script with case, written small: "для", "abonenta" -- after an
// abbreviation's full stop ("натис. для", "Ідентиф. абонента") the sentence
// goes on, where after a sentence's it would start with a capital.
static bool smallLetter(int32_t cp){
    if(cp >= 'a' && cp <= 'z') return true;
    if(cp < 0x80) return false;
    return uniIn(kUniCased, cp) && uniValue(kUniLowerDelta, cp, 0) == 0;
}
// Whether the full stop that ended word `prev` ends its sentence before word
// `next`: not when it is the ASCII full stop of an abbreviation, a small letter
// following it.
static bool endsSentence(const RunWord& prev, const RunWord& next){
    if(!(prev.endAfter || next.endBefore)) return false;
    if(next.endBefore) return true;
    return !(prev.lastEnd == '.' && next.letters && smallLetter(next.first));
}
// Whether a sentence ends between run `a` of text `ta` and run `b` of text
// `tb` (tb >= ta, b after a): a mark of kSentenceEnd in the text between them,
// the texts that lie between included.
static bool sentenceEndBetween(const std::vector<SpanText>& texts, size_t ta, size_t a, size_t tb, size_t b){
    auto scan = [](const std::string& t, size_t from, size_t to) {
        for(size_t i = from; i < to;){
            int used = 0;
            const int cp = utf8ToCodepoint((const unsigned char*)t.data() + i, used);
            if(used <= 0) used = 1;
            if(isSentenceEnd((uint32_t)cp)) return true;
            i += (size_t)used;
        }
        return false;
    };
    const ScriptRun& ra = texts[ta].runs[a];
    const ScriptRun& rb = texts[tb].runs[b];
    if(ta == tb) return scan(*texts[ta].text, (size_t)(ra.offset + ra.bytes), (size_t)rb.offset);
    if(scan(*texts[ta].text, (size_t)(ra.offset + ra.bytes), texts[ta].text->size())) return true;
    for(size_t t = ta + 1; t < tb; t++) if(texts[t].text && scan(*texts[t].text, 0, texts[t].text->size())) return true;
    return scan(*texts[tb].text, 0, (size_t)rb.offset);
}
// CLD2's answer for one sentence, kept with the span answers (dropped when the
// hints change): its summary language, its top three and how much of the text
// each covers, and whether CLD2 calls itself reliable.
static const Cld2Unit& cld2Unit(const char* bytes, int len, int script, const HintStatePtr& hintState){
    int detectBytes = len;
    if(detectBytes > 1024){
        detectBytes = 1024;
        while(detectBytes > 0 && ((unsigned char)bytes[detectBytes] & 0xC0) == 0x80) detectBytes--;
    }
    Cld2Cache& cache = cld2Cache();
    if(cache.spanHints != hintState){ cache.spans.clear(); cache.units.clear(); cache.hinted.clear(); cache.spanHints = hintState; }
    std::string key;
    key.reserve((size_t)detectBytes + 1);
    key += (char)script;
    key.append(bytes, (size_t)detectBytes);
    auto hit = cache.units.find(key);
    if(hit != cache.units.end()) return hit->second;
    // As the span path asks: no content-language hint, the per-script hint
    // (UNKNOWN wherever two or more enabled languages write the script).
    const std::vector<std::string>& hintCodes = hintState->codes;
    const int scriptHint = scriptLanguageHintOf(*hintState, script);
    CLD2::CLDHints hints = {nullptr, nullptr, CLD2::UNKNOWN_ENCODING,
                            hintCodes.empty() ? CLD2::UNKNOWN_LANGUAGE : (CLD2::Language)scriptHint};
    Cld2Unit u;
    double score3[3];
    int textBytes = 0;
    std::string clean;
    const char* safe = cld2Bytes(bytes, detectBytes, clean);
    u.summary = CLD2::ExtDetectLanguageSummary(safe, detectBytes, true, &hints, 0x4000,
                                                u.lang3, u.percent3, score3, nullptr, &textBytes, &u.reliable);
    if(cache.units.size() >= kCld2CacheMax) cache.units.clear();
    return cache.units.emplace(std::move(key), u).first->second;
}
// CLD2's score for a sentence read as `lang`: CLD2 told (its language hint)
// that the text is that language, how well the text fits that language's
// tables -- the normalized score of its answer, 0 when even then it names
// another language. Cached with the sentence answers.
static double cld2HintedScore(const char* bytes, int len, CLD2::Language lang){
    int detectBytes = len;
    if(detectBytes > 1024){
        detectBytes = 1024;
        while(detectBytes > 0 && ((unsigned char)bytes[detectBytes] & 0xC0) == 0x80) detectBytes--;
    }
    Cld2Cache& cache = cld2Cache();
    std::string key = std::to_string((int)lang);
    key += '\x01';
    key.append(bytes, (size_t)detectBytes);
    auto hit = cache.hinted.find(key);
    if(hit != cache.hinted.end()) return hit->second;
    CLD2::CLDHints hints = {nullptr, nullptr, CLD2::UNKNOWN_ENCODING, lang};
    CLD2::Language lang3[3];
    int percent3[3];
    double score3[3];
    int textBytes = 0;
    bool reliable = false;
    std::string clean;
    const char* safe = cld2Bytes(bytes, detectBytes, clean);
    const CLD2::Language summary = CLD2::ExtDetectLanguageSummary(safe, detectBytes, true, &hints, 0x4000,
                                                                  lang3, percent3, score3, nullptr, &textBytes, &reliable);
    const double score = summary == lang ? score3[0] : 0.0;
    if(cache.hinted.size() >= kCld2CacheMax) cache.hinted.clear();
    cache.hinted.emplace(std::move(key), score);
    return score;
}
// The first of `langs` CLD2 names for a sentence -- its summary, then its top
// three, each covering at least one percent -- that `allowed` allows, and
// whether that is CLD2's own first answer; langs.size() when it names none.
static size_t cld2Pick(const Cld2Unit& u, const std::vector<std::string>& langs, uint64_t allowed, bool& top){
    const size_t L = langs.size();
    auto indexOf = [&](CLD2::Language lang) -> size_t {
        if(lang == CLD2::UNKNOWN_LANGUAGE) return L;
        const char* code = CLD2::LanguageCode(lang);
        if(!code) return L;
        const std::string c = canonicalLanguage(code);
        for(size_t l = 0; l < L; l++) if(canonicalLanguage(langs[l]) == c) return l;
        return L;
    };
    top = false;
    size_t l = indexOf(u.summary);
    if(l < L && allows(allowed, l)){ top = true; return l; }
    for(int rank = 0; rank < 3; rank++){
        if(u.percent3[rank] < 1) continue;
        l = indexOf(u.lang3[rank]);
        if(l < L && allows(allowed, l)){ top = rank == 0 && u.lang3[0] == u.summary; return l; }
    }
    return L;
}
// THE LANGUAGE A SCRIPT WAS LAST READ IN, per slot, for the life of the
// process; a new language list starts afresh. A screen reader reads a page and
// then, label by label, its parts: a label CLD2 cannot be sure of ("ब्लूटूथ",
// written alike in Hindi and Marathi) is read in the language the page was.
struct ScriptContext { std::mutex mutex; std::shared_ptr<const void> hints; std::string lang[7]; };
static ScriptContext& scriptContext(){ static ScriptContext context; return context; }
static std::string contextLanguage(int s, const HintStatePtr& hintState){
    ScriptContext& c = scriptContext();
    std::lock_guard<std::mutex> lock(c.mutex);
    if(c.hints != hintState){ c.hints = hintState; for(std::string& l : c.lang) l.clear(); }
    return (s >= 0 && s < 7) ? c.lang[s] : std::string();
}
static void rememberContext(int s, const std::string& lang, const HintStatePtr& hintState){
    ScriptContext& c = scriptContext();
    std::lock_guard<std::mutex> lock(c.mutex);
    if(c.hints != hintState){ c.hints = hintState; for(std::string& l : c.lang) l.clear(); }
    if(s >= 0 && s < 7) c.lang[s] = lang;
}
// Where a word's letters say it is another language than its sentence, the
// word is read in that language -- only in the scripts whose letters do say
// so: Cyrillic (Ukrainian ї є і ґ, Russian ы э ъ ё), Arabic (Urdu's ٹ ں ے ہ ک ی
// against Arabic's ة ي ك ى ه) and Bengali (Assamese's ৰ ৱ). Not the Latin
// script, where an accent is a loanword ("café" in English), not Devanagari,
// where the letters say too little, nor Han.
static bool lettersSwitchWords(int s){ return s == 2 || s == 3 || s == 6; }
// How many lettered words a sentence needs before CLD2 alone may name it,
// per shared slot. Measured over the language suite's held-out texts read as a
// screen reader reads them (one after another, the language changing between
// texts with probability 0.1 / 0.3): Devanagari at 3 -- a shorter text is read
// in the script's last language -- Marathi 86.9 -> 93.2% and Nepali 88.4 ->
// 93.9% at 0.1 (Hindi 99.7 -> 99.3), the whole set 96.2 -> 98.1%; at 1, CLD2
// on its own, nothing gained there. Every other slot at 1: on Arabic script the
// letters already decide (a context there sent short Arabic texts after Urdu
// ones to Urdu: 99.8 -> 98.4% at 0.3), and on Han there are no spaces to count
// words by (Chinese 93 -> 37% at 2).
static const int kSureWords[7] = {1, 1, 1, 1, 3, 1, 1};
// A sentence whose letters rule a language out only through the keyboard it was
// typed on (kbCounterparts) is that language when CLD2, reading the whole
// sentence, names it first and calls itself reliable, and the sentence has at
// least this many lettered words (owner, 2026-11-04). Measured over the language
// suite's held-out Arabic-script texts, typed again with the other keyboard's
// letters: Persian with ي ك read right 71.0 -> 87.7%, Arabic with ی ک 39.7 ->
// 75.7%, Urdu with ي ك 72.8 -> 73.7% (its own letters ے ہ ں decide it anyway);
// at 3 words 86.8 / 70.2%. The suite's own texts: two Persian sentences typed
// with ك ي ("ما را به راه راست هدايت كن") Persian now, one three-word Arabic
// line ("لكل فرد حق", CLD2 says Urdu) Urdu now, nothing else changed. Letting
// the keyboard letters count both ways everywhere -- every word too -- read
// keyboard text best (94%) and mixed text worst: an Urdu or Persian sentence
// running into an Arabic one with no stop between, both right 85.3 -> 62.7%
// (Urdu + Arabic), 37.0 -> 17.0% (Arabic + Persian). Not taken.
static const int kKeyboardWords = 2;
// HINDI BESIDE MARATHI OR NEPALI (owner, 2026-11-04: "Hindi aur Marathi ... fix
// karna hai"). CLD2 reads most short Marathi and Nepali text as Hindi -- the
// three are one close set in its tables and Hindi has the most text -- so a
// Marathi label CLD2 cannot place ("स्थान सेटिंग्ज", "तू जर्मन बोलतेस का?") was
// Hindi. Told the text IS Marathi (its language hint), CLD2 gives a score for how
// well the text fits Marathi; a Hindi text scores far lower read as Marathi than
// read as Hindi (over the suite's tune half, a median e^-1.5 of it), a Marathi
// one CLD2 calls Hindi close to it (median e^-0.14). So a sentence CLD2 names
// Hindi is Marathi (Nepali) when its score read as Marathi (Nepali) is above
// e^kCloseScoreLog times its score read as Hindi -- and NOT sure: it does not set
// the script's context, and where a context is set the context reads it, so a
// Hindi page keeps its Hindi labels. CLD2's own numbers, no table of ours.
// Measured on the held-out half, beside the letter rules (TEXT_NEVER):
//   one text read alone      Marathi 91.2 -> 93.7%, Nepali 89.5 -> 91.2 / 91.6%,
//                            Hindi 99.8 -> 99.3% (with Marathi), 99.4 -> 98.2%
//                            (with Marathi and Nepali): labels alike in all
//                            three ("नियंत्रण", "मोबाइल नेटवर्क") go the other way;
//   two texts in one message both right +2.7 to +4.0 points;
//   texts one after another  the language changing with P 0.1: Marathi 94.4 ->
//                            95.3%, Nepali 94.3 -> 96.8%, Hindi 99.3 -> 99.1% (one
//                            text of 580) and equal in every other set; P 0.3:
//                            Hindi equal everywhere, Marathi and Nepali better.
// At e^-0.05 half the gain and half the loss; at e^-0.15 and below more Hindi lost.
static const double kCloseScoreLog = -0.1;
static void nameSharedSentences(std::vector<SpanText>& texts, int s, const std::vector<std::string>& langs,
                                const HintStatePtr& hintState){
    struct Word { size_t t; size_t r; RunWord w; bool sentence; };
    std::vector<Word> words;
    std::vector<RunWord> inRun;
    bool havePrev = false;
    size_t prevT = 0, prevR = 0;
    for(size_t t = 0; t < texts.size(); t++){
        if(!texts[t].named) continue;
        for(size_t r = 0; r < texts[t].runs.size(); r++){
            const ScriptRun& run = texts[t].runs[r];
            if(run.script != s) continue;
            runWords(*texts[t].text, run.offset, run.offset + run.bytes, inRun);
            const bool between = havePrev && sentenceEndBetween(texts, prevT, prevR, t, r);
            for(size_t k = 0; k < inRun.size(); k++){
                bool sentence = !words.empty() && endsSentence(words.back().w, inRun[k]);
                if(k == 0) sentence = sentence || between;
                words.push_back({t, r, inRun[k], sentence});
            }
            havePrev = true;
            prevT = t;
            prevR = r;
        }
    }
    const size_t W = words.size(), L = langs.size();
    // GUESTS (2026-10-29, kept): in a sentence where another script has more
    // lettered words than this one ("ज्ञान के साथ अच्छे اخلاق और जिम्मेदारी भी
    // ضروری हैं।"), this script's words are guests, and each run of them is a
    // text of its own -- named by its letters and CLD2, never by the context.
    std::vector<char> guest(W, 0);
    {
        std::vector<int> sentOf;
        sentOf.reserve(W);
        std::vector<std::vector<int>> counts(1, std::vector<int>(64, 0));
        std::vector<RunWord> all;
        bool anyRun = false, anyWord = false, lastEndAfter = false;
        RunWord lastWord{-1, -1, false, false, false};
        size_t pT = 0, pR = 0;
        for(size_t t = 0; t < texts.size(); t++){
            if(!texts[t].named) continue;
            for(size_t r = 0; r < texts[t].runs.size(); r++){
                const ScriptRun& run = texts[t].runs[r];
                if(anyRun && sentenceEndBetween(texts, pT, pR, t, r)) counts.emplace_back(64, 0);
                runWords(*texts[t].text, run.offset, run.offset + run.bytes, all);
                for(const RunWord& w : all){
                    if(anyWord && (lastEndAfter || w.endBefore)
                        && !(lastWord.lastEnd == '.' && !w.endBefore && w.letters && smallLetter(w.first)))
                        counts.emplace_back(64, 0);
                    if(w.letters && run.script >= 0 && run.script < 64) counts.back()[(size_t)run.script]++;
                    if(run.script == s) sentOf.push_back((int)counts.size() - 1);
                    lastEndAfter = w.endAfter;
                    lastWord = w;
                    anyWord = true;
                }
                anyRun = true;
                pT = t;
                pR = r;
            }
        }
        if(sentOf.size() == W){
            for(size_t i = 0; i < W; i++){
                const std::vector<int>& c = counts[(size_t)sentOf[i]];
                for(size_t x = 0; x < 64; x++)
                    if((int)x != s && c[x] > c[(size_t)s]){ guest[i] = 1; break; }
            }
        }
    }
    // The units: a sentence of the script; a guest run on its own.
    std::vector<size_t> unitOf(W, 0);
    std::vector<std::pair<size_t, size_t>> units;   // first and last word
    for(size_t i = 0; i < W; i++){
        const bool runChange = i > 0 && (words[i].t != words[i - 1].t || words[i].r != words[i - 1].r);
        const bool start = i == 0 || words[i].sentence || ((guest[i] || guest[i - 1]) && runChange);
        if(start) units.push_back({i, i});
        else units.back().second = i;
        unitOf[i] = units.size() - 1;
    }
    const std::vector<LetterLang> info = letterLangs(s, langs);
    const uint64_t everyLang = allOf(L);
    // Each word's letters, and on the Arabic script also with the other
    // keyboard's letters counted as their counterparts (kbCounterparts).
    std::vector<uint64_t> letters(W, everyLang), lettersKb(W, everyLang);
    for(size_t i = 0; i < W; i++){
        if(!words[i].w.letters) continue;
        const std::string& text = *texts[words[i].t].text;
        const char* at = text.data() + words[i].w.start;
        const size_t n = (size_t)(words[i].w.end - words[i].w.start);
        const uint64_t a = lettersAllow(s, at, n, info, true);
        letters[i] = a ? a : everyLang;
        if(s == 3){ const uint64_t k = lettersAllow(s, at, n, info, true, true); lettersKb[i] = k ? k : everyLang; }
    }
    auto sameRun = [&](size_t x, size_t y) { return words[x].t == words[y].t && words[x].r == words[y].r; };
    // A unit's text: each run's part of it -- a whole run with the spaces and
    // marks around its words -- joined by a space between runs.
    auto unitText = [&](size_t first, size_t last) {
        std::string joined;
        for(size_t i = first; i <= last;){
            size_t end = i;
            while(end < last && sameRun(end + 1, i)) end++;
            const ScriptRun& run = texts[words[i].t].runs[words[i].r];
            const int from = (i == 0 || !sameRun(i - 1, i)) ? run.offset : words[i].w.start;
            const int to = (end + 1 >= W || !sameRun(end + 1, i)) ? run.offset + run.bytes : words[end].w.end;
            if(!joined.empty()) joined += ' ';
            joined.append(*texts[words[i].t].text, (size_t)from, (size_t)(to - from));
            i = end + 1;
        }
        return joined;
    };
    // kb: named by CLD2 against letters another keyboard typed (kKeyboardWords).
    struct Unit { uint64_t own; size_t lang; bool sure; size_t pick; bool guest; int lettered; bool kb; };
    std::vector<Unit> named(units.size());
    for(size_t u = 0; u < units.size(); u++){
        Unit& n = named[u];
        n.lettered = 0;
        for(size_t i = units[u].first; i <= units[u].second; i++) n.lettered += words[i].w.letters ? 1 : 0;
        const std::string joined = unitText(units[u].first, units[u].second);
        // The sentence's letters and marks together (the danda, "۔" count here).
        n.own = lettersAllow(s, joined.data(), joined.size(), info);
        if(!n.own) n.own = everyLang;          // letters that rule each other out say nothing
        // The same with the other keyboard's letters counted as theirs.
        uint64_t ownKb = n.own;
        if(s == 3){ ownKb = lettersAllow(s, joined.data(), joined.size(), info, false, true); if(!ownKb) ownKb = everyLang; }
        n.guest = guest[units[u].first] != 0;
        n.lang = L;
        n.sure = false;
        n.pick = L;
        n.kb = false;
        if(ownKb == n.own && n.own != everyLang && oneBit(n.own)){ n.lang = firstBit(n.own); n.sure = true; continue; }
        const Cld2Unit answer = cld2Unit(joined.data(), (int)joined.size(), s, hintState);
        bool top = false;
        if(ownKb != n.own){
            // Letters another keyboard types ruled a language out: CLD2's own
            // reliable first answer may still name it (kKeyboardWords); else
            // the letters decide as before.
            const size_t kbPick = cld2Pick(answer, langs, ownKb, top);
            if(kbPick < L && !allows(n.own, kbPick) && top && answer.reliable && n.lettered >= kKeyboardWords){
                n.lang = kbPick; n.sure = true; n.own = ownKb; n.kb = true; continue;
            }
            if(n.own != everyLang && oneBit(n.own)){ n.lang = firstBit(n.own); n.sure = true; continue; }
        }
        n.pick = cld2Pick(answer, langs, n.own, top);
        bool closeScore = false;
        if(s == 4 && n.pick < L && canonicalLanguage(langs[n.pick]) == "hi"){
            // Hindi beside Marathi or Nepali: CLD2's scores read as each (kCloseScoreLog).
            double hindi = -1.0, best = kCloseScoreLog;
            size_t to = L;
            for(size_t l = 0; l < L; l++){
                const std::string c = canonicalLanguage(langs[l]);
                if((c != "mr" && c != "ne") || !allows(n.own, l)) continue;
                if(hindi < 0) hindi = cld2HintedScore(joined.data(), (int)joined.size(), CLD2::HINDI);
                const double other = cld2HintedScore(joined.data(), (int)joined.size(), c == "mr" ? CLD2::MARATHI : CLD2::NEPALI);
                const double v = std::log((other + 1.0) / (hindi + 1.0));
                if(v > best){ best = v; to = l; }
            }
            if(to < L){ n.pick = to; closeScore = true; }
        }
        if(n.pick < L && top && answer.reliable && n.lettered >= kSureWords[s] && !closeScore){ n.lang = n.pick; n.sure = true; }
    }
    // The script's first enabled language (the table setLanguageHints builds),
    // where nothing else names one.
    size_t fallback = L;
    {
        const int f = scriptLanguageFallbackOf(*hintState, s);
        const char* code = f == CLD2::UNKNOWN_LANGUAGE ? nullptr : CLD2::LanguageCode((CLD2::Language)f);
        if(code) for(size_t l = 0; l < L; l++) if(canonicalLanguage(langs[l]) == canonicalLanguage(code)){ fallback = l; break; }
    }
    const std::string context = contextLanguage(s, hintState);
    size_t contextAt = L;
    for(size_t l = 0; l < L; l++) if(canonicalLanguage(langs[l]) == canonicalLanguage(context)) contextAt = l;
    for(size_t u = 0; u < units.size(); u++){
        Unit& n = named[u];
        if(n.sure) continue;
        size_t lang = L;
        // Not sure: the language the script was last read in (not for a guest);
        // then CLD2's best guess; then the script's first enabled language.
        // Not the sentence beside it in the same text: measured, a short
        // sentence of one language beside one of another (a Marathi line after
        // a Hindi one) went with its neighbour -- the two languages of such a
        // pair both right 93.9% without that, 84.3% with it.
        if(!n.guest && contextAt < L && allows(n.own, contextAt)) lang = contextAt;
        if(lang == L) lang = n.pick;
        if(lang == L && fallback < L && allows(n.own, fallback)) lang = fallback;
        if(lang == L) lang = n.own != everyLang ? firstBit(n.own) : (fallback < L ? fallback : 0);
        n.lang = lang;
    }
    // What the script was last read in: the last sentence that was sure (not a
    // guest). A label read again on its own does not move it.
    for(size_t u = units.size(); u-- > 0;)
        if(named[u].sure && !named[u].guest){ rememberContext(s, langs[named[u].lang], hintState); break; }
    std::vector<size_t> wordLang(W, 0);
    for(size_t u = 0; u < units.size(); u++)
        for(size_t i = units[u].first; i <= units[u].second; i++) wordLang[i] = named[u].lang;
    // A word whose letters say it is one other language is read in it; the
    // words between two such words of the same language join them.
    if(lettersSwitchWords(s) && L >= 2){
        for(size_t u = 0; u < units.size(); u++){
            const size_t own = named[u].lang;
            size_t lastForeign = W;
            size_t lastLang = L;
            for(size_t i = units[u].first; i <= units[u].second; i++){
                if(!words[i].w.letters) continue;
                // In a sentence CLD2 named against another keyboard's letters,
                // those letters do not take a word away from it.
                const uint64_t a = named[u].kb ? lettersKb[i] : letters[i];
                if(a == everyLang || allows(a, own) || !oneBit(a)) continue;
                const size_t f = firstBit(a);
                if(lastForeign < W && lastLang == f){
                    bool fits = true;
                    for(size_t k = lastForeign + 1; k < i && fits; k++)
                        if(words[k].w.letters && !allows(named[u].kb ? lettersKb[k] : letters[k], f)) fits = false;
                    if(fits) for(size_t k = lastForeign + 1; k < i; k++) wordLang[k] = f;
                }
                wordLang[i] = f;
                lastForeign = i;
                lastLang = f;
            }
        }
    }
    // Pieces: a word ends where the next word of its run starts, the run's last
    // word at the run's end.
    for(size_t i = 0; i < W; i++){
        const Word& w = words[i];
        const ScriptRun& run = texts[w.t].runs[w.r];
        const bool lastOfRun = i + 1 >= W || words[i + 1].t != w.t || words[i + 1].r != w.r;
        const int end = lastOfRun ? run.offset + run.bytes : words[i + 1].w.start;
        texts[w.t].pieces[w.r].push_back({end, langs[wordLang[i]]});
    }
    // A run with no word in it (none can have one: a run starts at a letter)
    // still gets its language.
    for(SpanText& t : texts){
        if(!t.named) continue;
        for(size_t r = 0; r < t.runs.size(); r++)
            if(t.runs[r].script == s && t.pieces[r].empty())
                t.pieces[r].push_back({t.runs[r].offset + t.runs[r].bytes, W ? langs[wordLang[0]] : langs[0]});
    }
}

// Every run is named. A script one enabled language writes (or none, or a
// script one language is read in) run by run (nameRunAlone); a script two or
// more enabled languages write sentence by sentence (nameSharedSentences), over
// every text of the utterance together -- processDirect's chunks are one
// utterance, so an English word inside an Urdu sentence does not leave the
// Urdu on either side of it to be guessed alone.
static void nameSpanTexts(std::vector<SpanText>& texts, const HintStatePtr& hintState){
    std::vector<std::string> slotLangs[7];
    for(int s = 1; s <= 6; s++) slotLanguages(s, hintState->codes, slotLangs[s]);
    for(SpanText& t : texts){
        if(!t.named) continue;
        t.pieces.assign(t.runs.size(), {});
        for(size_t r = 0; r < t.runs.size(); r++){
            const ScriptRun& run = t.runs[r];
            if(run.script >= 1 && run.script <= 6 && slotLangs[run.script].size() >= 2) continue;
            t.pieces[r].push_back({run.offset + run.bytes, nameRunAlone(*t.text, run, hintState)});
        }
    }
    for(int s = 1; s <= 6; s++)
        if(slotLangs[s].size() >= 2) nameSharedSentences(texts, s, slotLangs[s], hintState);
}

// The named runs of one text as nativeGetLanguages carries them: lang, latin
// flag, text triples, flattened; a piece that follows one of the same language
// and flag is merged into it, and past kMaxSpans the last span stretches.
static std::vector<std::string> spanTriples(SpanText& t, bool blankWhole){
    struct ScriptSpan { int offset; int bytes; std::string lang; bool latin; };
    std::vector<ScriptSpan> spans;
    const int kMaxSpans = 128;
    auto pushSpan = [&](int start, int len, const std::string& lang, bool latin) {
        if (!spans.empty()
            && spans.back().offset + spans.back().bytes == start
            && spans.back().latin == latin
            && spans.back().lang == lang) {
            spans.back().bytes += len;
            return;
        }
        if ((int)spans.size() >= kMaxSpans) {
            if (!spans.empty()) spans.back().bytes = (start + len) - spans.back().offset;
            return;
        }
        ScriptSpan newSpan;
        newSpan.offset = start; newSpan.bytes = len;
        newSpan.lang = lang;
        newSpan.latin = latin;
        spans.push_back(newSpan);
    };
    for (size_t r = 0; r < t.runs.size(); r++) {
        const ScriptRun& run = t.runs[r];
        // latin = (script == 1); script 0 (nothing classified) is latin too.
        const bool latin = run.script == 1 || run.script == 0;
        int at = run.offset;
        for (const auto& piece : t.pieces[r]) {
            if (piece.first > at) pushSpan(at, piece.first - at, piece.second, latin);
            at = piece.first;
        }
    }
    const std::string& text = *t.text;
    std::vector<std::string> flat;
    flat.reserve(spans.size() * 3);
    const int textBytesTotal = (int)text.size();
    for(size_t scriptIdx=0; scriptIdx<spans.size(); scriptIdx++){
        ScriptSpan& span = spans[scriptIdx];
        // nativeGetLanguages CLAMPS rather than dropping (0x652f8c): a negative
        // offset or one past the end is skipped, and an overlong span is cut to
        // what is left of the text. Neither can happen -- the walk only emits
        // ranges inside it -- but this is the shape.
        if(span.offset < 0) continue;
        if(textBytesTotal <= span.offset) continue;
        int spanBytes = span.bytes;
        if(span.offset + spanBytes > textBytesTotal) spanBytes = textBytesTotal - span.offset;
        if(spanBytes < 1) continue;
        flat.push_back(std::move(span.lang));
        flat.push_back(span.latin ? "1" : "0");
        // blankWhole: a span that IS the whole text goes as "" -- the same
        // string processDirect used to build here and then clear.
        if (blankWhole && span.offset == 0 && spanBytes == textBytesTotal) flat.emplace_back();
        else flat.push_back(text.substr(span.offset, (size_t)spanBytes));
    }
    return flat;
}
// The spans of one text: lang, latin flag, text triples, flattened, exactly as
// nativeFoldAndDetect's array carries them.
static std::vector<std::string> languageSpansFlat(const std::string& text, bool blankWhole = false){
    const HintStatePtr hintState = currentHintState();
    std::vector<SpanText> texts(1);
    texts[0].text = &text;
    texts[0].named = true;
    scanScriptRuns(text, texts[0].runs);
    nameSpanTexts(texts, hintState);
    return spanTriples(texts[0], blankWhole);
}
// The fold, then the spans of the folded text: element 0 is the folded text,
// lang / latin / text triples follow. With `singleStops` and a fold that is a
// single UTF-16 unit the spans are not computed, because the caller answers
// that case without them. Shared by nativeFoldAndDetect and processDirect.
//
// `alreadyFolded` (owner, 2026-10-01): processDirect's chunks are pieces of the
// text buildMixChunks has ALREADY folded, cut at code-point boundaries, plus the
// ASCII spaces respaceDigits adds. The fold maps code point by code point and
// f(f(c)) == f(c) for all 1,114,112 code points (corebytes/foldtwice.cpp), so
// folding such a chunk again cannot change it; it only cost a scan and a copy.
static std::vector<std::string> foldAndSpansFlat(const std::string& text, bool singleStops, bool alreadyFolded, bool forRecord){
    // Text with nothing to fold is used as it is, not copied (owner, 2026-10-01).
    std::string foldedCopy;
    bool fold = !alreadyFolded && needsFancyFold(text);
    if(fold) foldedCopy = normalizeFancyText(text);
    const std::string& folded = fold ? foldedCopy : text;
    // UTF-16 length of the folded text: one unit below U+10000, two above.
    // Only "is it exactly one" matters here.
    int units = 0;
    for(size_t k=0; k<folded.size() && units<2; k++){
        unsigned char b=(unsigned char)folded[k];
        if((b & 0xC0) == 0x80) continue;
        units += (b >= 0xF0) ? 2 : 1;
    }
    std::vector<std::string> flat;
    // forRecord (processDirect): the fold slot is "" -- the record already
    // carries the chunk's text, which IS the fold there (alreadyFolded).
    if(forRecord) flat.emplace_back(); else flat.push_back(folded);
    if(!(singleStops && units == 1)){
        std::vector<std::string> spans = languageSpansFlat(folded, forRecord);
        flat.insert(flat.end(), std::make_move_iterator(spans.begin()), std::make_move_iterator(spans.end()));
    }
    return flat;
}
// processDirect's records (mix and multilingual): for each chunk of type 0, 1
// or 2 that is not empty, what foldAndSpansFlat(chunk, singleStops, true, true)
// answers for it -- the fold slot as "" (the record carries the chunk's text,
// which is the fold: buildMixChunks folded it), then the triples, a span
// covering the whole chunk as "" -- and nothing for any other chunk. Unlike
// foldAndSpansFlat one chunk at a time, the chunks' runs are named together
// (nameSpanTexts): the chunks are one utterance, so a sentence of a shared
// script that an English word or a number cuts into chunks is still ONE
// sentence, named once; the chunks in between are read for their sentence ends.
static std::vector<std::vector<std::string>> chunksSpansFlat(const std::vector<ChunkResult>& chunks, bool singleStops){
    std::vector<std::vector<std::string>> out(chunks.size());
    const HintStatePtr hintState = currentHintState();
    std::vector<SpanText> texts(chunks.size());
    for(size_t i = 0; i < chunks.size(); i++){
        texts[i].text = &chunks[i].text;
        if(chunks[i].type < 0 || chunks[i].type > 2 || chunks[i].text.empty()) continue;
        out[i].emplace_back();
        // The UTF-16 length: with singleStops a single unit is answered without
        // spans (foldAndSpansFlat).
        const std::string& t = chunks[i].text;
        int units = 0;
        for(size_t k = 0; k < t.size() && units < 2; k++){
            unsigned char b = (unsigned char)t[k];
            if((b & 0xC0) == 0x80) continue;
            units += (b >= 0xF0) ? 2 : 1;
        }
        if(singleStops && units == 1) continue;
        texts[i].named = true;
        scanScriptRuns(t, texts[i].runs);
    }
    nameSpanTexts(texts, hintState);
    for(size_t i = 0; i < chunks.size(); i++){
        if(!texts[i].named) continue;
        std::vector<std::string> triples = spanTriples(texts[i], true);
        out[i].insert(out[i].end(), std::make_move_iterator(triples.begin()), std::make_move_iterator(triples.end()));
    }
    return out;
}
// Every element is checked and released (2026-09-30). NewStringUTF can fail
// with an OutOfMemoryError pending, and JNI forbids the next call
// (SetObjectArrayElement) while one is; CheckJNI aborts the process on it.
// And each jstring is a LOCAL reference that lives until the native method
// returns -- up to 385 of them here (the folded text + 128 spans x 3) -- so it
// is dropped as soon as the array holds it.
// ONE Java string per distinct short value (owner, 2026-10-06). An answer
// repeats the same few short strings over and over -- every record's field
// count, its type, the retired "0", the "" fold slot, each span's "0"/"1"
// latin flag and its language code -- and each used to be its own
// NewStringUTF. Java strings are immutable, so one jstring can fill any
// number of array slots; the elements read back are equal() to what they were.
// Only strings of at most kShareMax bytes are shared, and at most kShareSlots
// of them, so the local references held until the end stay few.
// THE VALUES EVERY ANSWER REPEATS ARE MADE ONCE PER PROCESS (owner, 2026-10-07,
// item 4). A record's field count, its type, the retired "0", the "" fold slot
// and each span's "0"/"1" latin flag are the same handful of strings in every
// answer of every utterance; the per-call sharing above still made each one
// fresh on every call. A decimal 0..kConstMax-1 or "" is a GLOBAL ref now,
// created the first time it is needed and never again (a global ref is valid
// on every thread, and two threads racing make one each and keep one).
// Strings are immutable, so the slots read back exactly as before.
static jstring constantJavaString(JNIEnv* env, const std::string& value){
    constexpr int kConstMax = 400;   // 4 + 1 + 3 x 128 spans, the largest count
    static std::atomic<jstring> slots[kConstMax + 1];
    int index;
    if(value.empty()) index = kConstMax;
    else {
        if(value.size() > 3 || (value.size() > 1 && value[0] == '0')) return nullptr;
        index = 0;
        for(char c : value){ if(c < '0' || c > '9') return nullptr; index = index * 10 + (c - '0'); }
        if(index >= kConstMax) return nullptr;
    }
    jstring have = slots[index].load(std::memory_order_acquire);
    if(have) return have;
    jstring local = env->NewStringUTF(value.c_str());
    if(!local) return nullptr;                                   // exception pending
    jstring global = static_cast<jstring>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if(!global) return nullptr;
    jstring expected = nullptr;
    if(!slots[index].compare_exchange_strong(expected, global, std::memory_order_acq_rel)){
        env->DeleteGlobalRef(global);
        return expected;
    }
    return global;
}
static jobjectArray toJavaStringArray(JNIEnv* env, jclass stringClass, const std::vector<std::string>& flat){
    jobjectArray arr=env->NewObjectArray((jsize)flat.size(), stringClass, nullptr);
    if(!arr) return nullptr;                                  // OOM pending
    constexpr size_t kShareMax = 8;
    constexpr int kShareSlots = 32;
    const std::string* sharedKey[kShareSlots];
    jstring sharedRef[kShareSlots];
    int shared = 0;
    auto release = [&](){ for(int k=0;k<shared;k++) env->DeleteLocalRef(sharedRef[k]); };
    for(jsize i=0;i<(jsize)flat.size();i++){
        const std::string& value = flat[(size_t)i];
        jstring element = constantJavaString(env, value);
        if(!element && env->ExceptionCheck()){ release(); env->DeleteLocalRef(arr); return nullptr; }
        bool keep = element != nullptr;                          // a global ref is never deleted here
        if(!element && value.size() <= kShareMax){
            for(int k=0;k<shared;k++) if(*sharedKey[k] == value){ element = sharedRef[k]; keep = true; break; }
        }
        if(!element){
            element = newJavaString(env, value);
            if(!element){ release(); env->DeleteLocalRef(arr); return nullptr; }   // exception pending
            if(value.size() <= kShareMax && shared < kShareSlots){
                sharedKey[shared] = &value; sharedRef[shared] = element; shared++; keep = true;
            }
        }
        env->SetObjectArrayElement(arr, i, element);
        if(!keep) env->DeleteLocalRef(element);
        if(env->ExceptionCheck()){ release(); env->DeleteLocalRef(arr); return nullptr; }
    }
    release();
    return arr;
}
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_nativeFoldAndDetect(JNIEnv* env, jclass, jstring jText, jboolean singleStops){
    jclass stringClass = stringClassRef(env);
    if(!stringClass) return nullptr;
    std::string text;
    if(jText && !jstringToStd(env, jText, text)) return nullptr;
    return toJavaStringArray(env, stringClass, foldAndSpansFlat(text, singleStops == JNI_TRUE));
}

// ==========================================================================
//  THE TABLES, READ BACK AT AN UTTERANCE START IF THE KERNEL DROPPED THEM
//  (image_warm.h step 3). One mutex and a signal on the synthesis thread; the
//  worker does the rest.
// ==========================================================================
extern "C" JNIEXPORT void JNICALL
Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_nativeRewarmTables(JNIEnv*, jclass){
    evwarm::requestRewarm();
}

// ==========================================================================
//  RegisterNatives: every entry point bound at load, ONE AT A TIME, so a
//  signature that ever drifted from the Kotlin declaration costs only that
//  method its binding (ART then finds it by its exported name, as before) and
//  never the load. The Java_* names stay exported for exactly that reason.
//  tools/verify/registernatives/run.sh checks every signature against the
//  compiled class.
// ==========================================================================
static void registerNatives(JNIEnv* env){
    jclass cls = env->FindClass("com/sachinbaria/easyvoice/EasyVoiceTtsService");
    if (!cls) { env->ExceptionClear(); return; }
    static const JNINativeMethod methods[] = {
        {const_cast<char*>("setReadingSettings"), const_cast<char*>("([Ljava/lang/String;[I)V"),
         reinterpret_cast<void*>(Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setReadingSettings)},
        {const_cast<char*>("processDirect"), const_cast<char*>("(Ljava/lang/String;)[Ljava/lang/String;"),
         reinterpret_cast<void*>(Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_processDirect)},
        {const_cast<char*>("nativeFoldAndDetect"), const_cast<char*>("(Ljava/lang/String;Z)[Ljava/lang/String;"),
         reinterpret_cast<void*>(Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_nativeFoldAndDetect)},
        {const_cast<char*>("setIsoMap"), const_cast<char*>("([Ljava/lang/String;[Ljava/lang/String;)V"),
         reinterpret_cast<void*>(Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setIsoMap)},
        {const_cast<char*>("setLanguageHints"), const_cast<char*>("([Ljava/lang/String;)V"),
         reinterpret_cast<void*>(Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setLanguageHints)},
        {const_cast<char*>("setDetectSets"), const_cast<char*>("([Ljava/lang/String;[Ljava/lang/String;)V"),
         reinterpret_cast<void*>(Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setDetectSets)},
        {const_cast<char*>("detectWindowOrSpans"),
         const_cast<char*>("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;ZZZ)[Ljava/lang/String;"),
         reinterpret_cast<void*>(Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_detectWindowOrSpans)},
        {const_cast<char*>("nativeRewarmTables"), const_cast<char*>("()V"),
         reinterpret_cast<void*>(Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_nativeRewarmTables)},
    };
    for (const JNINativeMethod& m : methods) {
        if (env->RegisterNatives(cls, &m, 1) != JNI_OK) env->ExceptionClear();
    }
    env->DeleteLocalRef(cls);
}
