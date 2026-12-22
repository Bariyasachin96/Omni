// WHAT A HINDI OR AN ENGLISH TEXT ACTUALLY SOUNDS LIKE THROUGH THE PIPER PATH.
//
// A Piper voice reads eSpeak NG's phonemes (piper_bridge.c), so a quality
// question -- "does it say the date, or does it say the word slash?" -- has an
// exact answer: run the app's own text path and print the IPA it hands the
// model.
//
// The chunks are the app's own: the REAL tts_engine_core.cpp, sliced by
// tools/verify/make_core_inc.py and driven through buildMixChunks with the
// Latin and non-Latin fallbacks (as tools/verify/segmenter does -- on the phone
// CLD2 decides inside the same span, which tools/verify/devanagari covers), so
// each chunk carries the language whose voice speaks it. The phonemes are the
// REAL eSpeak NG at the commit the APK carries, through the same three calls
// piper_bridge.c makes (espeak_Initialize, espeak_SetVoiceByName,
// espeak_TextToPhonemesWithTerminator), in the voice that chunk's language
// selects.
//
// The prepared text is NOT computed here: the rules live in Kotlin now
// (PiperText.kt, on android.icu), and cases.tsv's third column carries what they
// produce -- the same value app/src/androidTest/.../PiperTextTest.kt asserts on
// an emulator. This harness phonemises column 2 (the text before the rules) and
// column 3 (the text after them), so the sound of both is what it proves; run.sh
// runs both and check.py holds the difference.
//
// A sentence break is printed as "|" inside the IPA, because that is what the
// model hears as a full stop: Piper closes a sentence there and the next one
// starts with its own intonation, so a false break inside an abbreviation is
// audible even when every phoneme is right.
//
// usage: probe <espeak-ng-data dir> <cases.tsv> [--raw]
#include <espeak-ng/speak_lib.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include <map>

#include "core.inc"                 // the app's own buildMixChunks

// The eSpeak NG voice each chunk language is spoken by on the phone (a Piper
// voice's config carries its eSpeak voice name; these are the ones the voices
// for these languages carry).
static const char* espeakVoiceFor(const std::string& iso3){
    static const std::map<std::string, const char*> voices = {
        {"hin","hi"}, {"eng","en-us"}, {"guj","gu"}, {"mar","mr"}, {"ben","bn"},
        {"tam","ta"}, {"tel","te"}, {"pan","pa"}, {"urd","ur"}, {"ara","ar"},
        {"kan","kn"}, {"mal","ml"}, {"ori","or"}, {"nep","ne"}, {"san","sa"},
    };
    auto it = voices.find(iso3);
    return it == voices.end() ? nullptr : it->second;
}

// piper_bridge.c espeakPhonemes, clause by clause: the phonemes, the terminator
// the clause ended with, and whether eSpeak called it a sentence end.
static std::string phonemes(const std::string& text, const char* voice){
    if (espeak_SetVoiceByName(voice) != EE_OK) return "NO-VOICE";
    std::string out;
    const void* cursor = text.c_str();
    while (cursor != NULL) {
        int terminator = 0;
        const char* ph = espeak_TextToPhonemesWithTerminator(&cursor, espeakCHARS_AUTO, espeakPHONEMES_IPA, &terminator);
        terminator &= 0x000FFFFF;
        bool sentence = (terminator & 0x00080000) == 0x00080000;
        if (!out.empty()) out += " ";
        out += ph ? ph : "";
        if (sentence) out += "|";
    }
    return out;
}

int main(int argc, char** argv){
    if (argc < 3) { fprintf(stderr, "usage: probe <espeak-ng-data dir> <cases.tsv> [--raw]\n"); return 2; }
    const char* dataDir = argv[1];
    bool raw = argc > 3 && strcmp(argv[3], "--raw") == 0;

    FILE* f = fopen(argv[2], "r");
    if (!f) { fprintf(stderr, "no %s\n", argv[2]); return 2; }
    // id, the raw text, and what PiperText.prepare makes of it (empty: unchanged).
    struct Case { std::string id, raw, prepared; };
    std::vector<Case> cases;
    char line[16384];
    while (fgets(line, sizeof line, f)) {
        std::string s(line);
        while (!s.empty() && (s.back() == '\n' || s.back() == '\r')) s.pop_back();
        if (s.empty() || s[0] == '#') continue;
        size_t tab = s.find('\t');
        if (tab == std::string::npos) continue;
        std::string id = s.substr(0, tab);
        std::string rest = s.substr(tab + 1);
        size_t tab2 = rest.find('\t');
        std::string raw = tab2 == std::string::npos ? rest : rest.substr(0, tab2);
        std::string prepared = tab2 == std::string::npos ? "" : rest.substr(tab2 + 1);
        cases.push_back({id, raw, prepared});
    }
    fclose(f);

    if (espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, dataDir, 0) < 0) {
        fprintf(stderr, "eSpeak NG could not start with %s\n", dataDir);
        return 2;
    }

    // The app's reading settings: mix mode, Auto numbers, Auto punctuation,
    // smart numbers on, group size 1, English the Latin language and Hindi the
    // non-Latin one -- the owner's own setup.
    ReadingModes modes;
    modes.numberMode = 0;
    modes.punctuationMode = 0;
    modes.emojiMode = 0;
    modes.punctuationInFlow = true;
    modes.smartNumber = true;
    modes.smartNumberGroupSize = 1;
    modes.numberSpecific = "N";
    modes.punctuationSpecific = "P";
    modes.emojiSpecific = "E";

    for (auto& c : cases) {
        std::string prepared = raw || c.prepared.empty() ? c.raw : c.prepared;
        printf("CASE %s | %s\n", c.id.c_str(), c.raw.c_str());
        if (prepared != c.raw) printf("  TEXT | %s\n", prepared.c_str());
        std::vector<std::string> sentences{prepared};
        std::vector<ChunkResult> chunks = buildMixChunks(sentences, "eng", "hin", modes, "eng", 1, false, false);
        for (auto& chunk : chunks) {
            const char* voice = espeakVoiceFor(chunk.lang);
            if (voice == nullptr) {
                printf("  CHUNK %s - | %s | (no voice for this language)\n", chunk.lang.c_str(), chunk.text.c_str());
                continue;
            }
            printf("  CHUNK %s %s | %s | %s\n", chunk.lang.c_str(), voice, chunk.text.c_str(),
                   phonemes(chunk.text, voice).c_str());
        }
    }
    return 0;
}
