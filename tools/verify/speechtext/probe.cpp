// WHAT EACH CHUNK ACTUALLY SOUNDS LIKE, as IPA, through the real eSpeak NG.
//
//   probe <espeak-ng-data dir> <chunks file>
//
// The chunks are NOT made here. Driver.kt calls the app's own MixChunker (the
// Kotlin port of buildMixChunks) and writes one line per chunk; this reads that
// file and phonemises each chunk in the voice its language selects, through the
// same three calls piper_bridge.c makes (espeak_Initialize,
// espeak_SetVoiceByName, espeak_TextToPhonemesWithTerminator). So the C++ in this
// harness is the phonemiser and nothing else: the chunker it used to carry was
// the vehicle for a measurement about our Kotlin, and the Kotlin is now what runs.
//
// A Piper voice reads eSpeak NG's phonemes, so a quality question, "does it say
// the date, or does it say the word slash?", has an exact answer: this prints the
// IPA the app hands the model.
//
// A sentence break is printed as "|" inside the IPA, because that is what the
// model hears as a full stop: Piper closes a sentence there and the next one
// starts with its own intonation, so a false break inside an abbreviation is
// audible even when every phoneme is right.
//
// input lines (written by Driver.kt, tab separated):
//   CASE  <id>   <raw text>
//   TEXT  <text after PiperText.prepare>          (only when the rules changed it)
//   CHUNK <lang> <the chunk's text>
//
// output lines (read by check.py):
//   CASE <id> | <raw text>
//     TEXT | <prepared text>
//     CHUNK <lang> <voice> | <chunk text> | <IPA>
#include <espeak-ng/speak_lib.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include <map>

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
    if (argc < 3) { fprintf(stderr, "usage: probe <espeak-ng-data dir> <chunks file>\n"); return 2; }
    const char* dataDir = argv[1];

    FILE* f = fopen(argv[2], "r");
    if (!f) { fprintf(stderr, "probe: no chunks file at %s\n", argv[2]); return 2; }

    if (espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, dataDir, 0) < 0) {
        fprintf(stderr, "probe: eSpeak NG could not start with %s\n", dataDir);
        return 2;
    }

    std::vector<std::string> lines;
    {
        char line[16384];
        while (fgets(line, sizeof line, f)) {
            std::string s(line);
            while (!s.empty() && (s.back() == '\n' || s.back() == '\r')) s.pop_back();
            lines.push_back(s);
        }
        fclose(f);
    }

    int cases = 0, chunks = 0;
    for (auto& s : lines) {
        if (s.compare(0, 5, "CASE\t") == 0) {
            std::string rest = s.substr(5);
            size_t tab = rest.find('\t');
            if (tab == std::string::npos) continue;
            printf("CASE %s | %s\n", rest.substr(0, tab).c_str(), rest.substr(tab + 1).c_str());
            cases++;
        } else if (s.compare(0, 5, "TEXT\t") == 0) {
            printf("  TEXT | %s\n", s.substr(5).c_str());
        } else if (s.compare(0, 6, "CHUNK\t") == 0) {
            std::string rest = s.substr(6);
            size_t tab = rest.find('\t');
            if (tab == std::string::npos) continue;
            std::string lang = rest.substr(0, tab);
            std::string text = rest.substr(tab + 1);
            const char* voice = espeakVoiceFor(lang);
            if (voice == nullptr) {
                printf("  CHUNK %s - | %s | (no voice for this language)\n", lang.c_str(), text.c_str());
            } else {
                printf("  CHUNK %s %s | %s | %s\n", lang.c_str(), voice, text.c_str(),
                       phonemes(text, voice).c_str());
            }
            chunks++;
        }
    }
    if (cases == 0 || chunks == 0) {
        // NOTHING IN, NOTHING OUT: said loudly, because a run with no chunks would
        // otherwise reach check.py as "every expectation missing" and read as a page
        // of faults about the app.
        fprintf(stderr, "probe: %s held %d case(s) and %d chunk(s)\n", argv[2], cases, chunks);
        return 2;
    }
    fprintf(stderr, "probe: %d cases, %d chunks\n", cases, chunks);
    return 0;
}
