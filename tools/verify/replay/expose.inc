// ==========================================================================
//  tools/verify/replay -- PER-FUNCTION EXPOSURE
//
//  Appended by record.sh to a COPY of tts_engine_core.cpp, so it is the same
//  translation unit as the eleven span functions and can call them where they
//  are. It is never compiled into the app and nothing in app/src changes.
//
//  One `fn` line per function per case. A window in windows/run.sh owns exactly
//  one of these prefixes and reports its own name when it fails, which is the
//  point: a red says which function and which case, not "the replay failed".
// ==========================================================================
#include <cstdio>
#include <cstdlib>
#include <map>
#include <string>
#include <vector>

namespace {

std::string rpEscape(const std::string& in) {
    std::string o;
    for (size_t i = 0; i < in.size(); i++) {
        const unsigned char c = (unsigned char)in[i];
        if (c == '\\') o += "\\\\";
        else if (c == '\t') o += "\\t";
        else if (c == '\n') o += "\\n";
        else if (c == '\r') o += "\\r";
        else if (c < 0x20) { char b[8]; snprintf(b, sizeof b, "\\x%02x", c); o += b; }
        else o += (char)c;
    }
    return o;
}

std::string rpCode(int lang) {
    const char* code = Replay::LanguageCode(lang);
    return code ? std::string(code) : std::string("-");
}

std::string rpPieces(const SpanText& t) {
    std::string s;
    for (size_t r = 0; r < t.pieces.size(); r++) {
        if (r) s += ',';
        s += std::to_string(t.runs[r].offset + t.runs[r].bytes);
        s += ':';
        for (size_t p = 0; p < t.pieces[r].size(); p++) {
            if (p) s += '+';
            s += std::to_string(t.pieces[r][p].first);
            s += ':';
            s += t.pieces[r][p].second;
        }
    }
    return s.empty() ? "-" : s;
}

std::string rpJoin(const std::vector<std::string>& v) {
    if (v.empty()) return "-";
    std::string s;
    for (size_t i = 0; i < v.size(); i++) {
        if (i) s += '\x1f';
        s += rpEscape(v[i]);
    }
    return s;
}

}  // namespace

extern "C" {

// WHICH FUNCTION IS BEING RECORDED RIGHT NOW. A deliberately broken port can
// crash instead of answering -- the first mutation the gate tried named a text
// it never named -- and a harness that dies with it cannot say which window
// failed. The driver installs a handler that reads these two.
const char* rpCurrentFunction = "-";
long rpCurrentCase = -1;

// Every one of the eleven, over one text, with the hint state the driver set.
void rp_functions(const char* textPtr, size_t len, FILE* out) {
    const std::string text(textPtr, len);
    const HintStatePtr hintState = currentHintState();

    rpCurrentFunction = "cld2Unit";
    // 1. cld2Unit -- CLD2's answer for the whole text read as each script slot.
    for (int s = 1; s <= 6; s++) {
        const Cld2Unit& u = cld2Unit(text.c_str(), (int)text.size(), s, hintState);
        fprintf(out, "fn\tcld2Unit/%d\t%s|%s,%s,%s|%d,%d,%d|%d\n", s,
                rpCode(u.summary).c_str(), rpCode(u.lang3[0]).c_str(),
                rpCode(u.lang3[1]).c_str(), rpCode(u.lang3[2]).c_str(),
                u.percent3[0], u.percent3[1], u.percent3[2], (int)u.reliable);
    }

    rpCurrentFunction = "cld2HintedScore";
    // 2. cld2HintedScore -- CLD2 told the text is `lang`, one per enabled code.
    for (size_t i = 0; i < hintState->codes.size(); i++) {
        const int lang = Replay::LanguageFromCode(hintState->codes[i].c_str());
        if (lang == (int)CLD2::UNKNOWN_LANGUAGE) { fprintf(out, "fn\tcld2HintedScore/%s\t-\n", hintState->codes[i].c_str()); continue; }
        fprintf(out, "fn\tcld2HintedScore/%s\t%.9f\n", hintState->codes[i].c_str(),
                cld2HintedScore(text.c_str(), (int)text.size(), (CLD2::Language)lang));
    }

    rpCurrentFunction = "cld2Pick";
    // 3. cld2Pick -- CLD2's answer read against each slot's candidates, with
    //    every candidate allowed and with the first one disallowed.
    for (int s = 1; s <= 6; s++) {
        std::vector<std::string> langs;
        slotLanguages(s, hintState->codes, langs);
        if (langs.empty()) { fprintf(out, "fn\tcld2Pick/%d\t-\n", s); continue; }
        const Cld2Unit& u = cld2Unit(text.c_str(), (int)text.size(), s, hintState);
        bool top = false;
        const size_t all = cld2Pick(u, langs, allOf(langs.size()), top);
        bool topNoFirst = false;
        const size_t noFirst = cld2Pick(u, langs, allOf(langs.size()) & ~1ULL, topNoFirst);
        fprintf(out, "fn\tcld2Pick/%d\t%zu|%d|%zu|%d\n", s, all, (int)top, noFirst, (int)topNoFirst);
    }


    rpCurrentFunction = "nameRunAlone";
    // 5. nameRunAlone -- the language of each run on its own.
    {
        std::vector<SpanText> texts(1);
        texts[0].text = &text;
        scanScriptRuns(text, texts[0].runs);
        std::string s;
        for (size_t r = 0; r < texts[0].runs.size(); r++) {
            if (r) s += ',';
            s += std::to_string(texts[0].runs[r].script);
            s += ':';
            s += nameRunAlone(text, texts[0].runs[r], hintState);
        }
        fprintf(out, "fn\tnameRunAlone\t%s\n", s.empty() ? "-" : s.c_str());
    }

    rpCurrentFunction = "nameSharedSentences";
    // 6. nameSharedSentences -- the sentence-by-sentence branch, per shared slot.
    for (int s = 1; s <= 6; s++) {
        std::vector<std::string> langs;
        slotLanguages(s, hintState->codes, langs);
        if (langs.size() < 2) { fprintf(out, "fn\tnameSharedSentences/%d\t-\n", s); continue; }
        std::vector<SpanText> texts(1);
        texts[0].text = &text;
        texts[0].named = true;
        scanScriptRuns(text, texts[0].runs);
        texts[0].pieces.assign(texts[0].runs.size(), {});
        nameSharedSentences(texts, s, langs, hintState);
        fprintf(out, "fn\tnameSharedSentences/%d\t%s\n", s, rpPieces(texts[0]).c_str());
    }

    rpCurrentFunction = "nameSpanTexts";
    // 7. nameSpanTexts -- every run named, shared scripts included.
    {
        std::vector<SpanText> texts(1);
        texts[0].text = &text;
        texts[0].named = true;
        scanScriptRuns(text, texts[0].runs);
        nameSpanTexts(texts, hintState);
        fprintf(out, "fn\tnameSpanTexts\t%s\n", rpPieces(texts[0]).c_str());

        rpCurrentFunction = "spanTriples";
        // 8. spanTriples -- the same named text, flattened as the app carries it.
        std::vector<SpanText> copy(1);
        copy[0].text = &text;
        copy[0].named = true;
        scanScriptRuns(text, copy[0].runs);
        nameSpanTexts(copy, hintState);
        fprintf(out, "fn\tspanTriples\t%s\n", rpJoin(spanTriples(copy[0], false)).c_str());
        fprintf(out, "fn\tspanTriples/blank\t%s\n", rpJoin(spanTriples(copy[0], true)).c_str());
    }

    rpCurrentFunction = "languageSpansFlat";
    // 9. languageSpansFlat -- the whole span walk, from the text alone.
    fprintf(out, "fn\tlanguageSpansFlat\t%s\n", rpJoin(languageSpansFlat(text, false)).c_str());
    fprintf(out, "fn\tlanguageSpansFlat/blank\t%s\n", rpJoin(languageSpansFlat(text, true)).c_str());

    rpCurrentFunction = "foldAndSpansFlat";
    // 10. foldAndSpansFlat -- the fold, then the walk, in the two shapes the
    //     app asks for: processDirect's (singleStops false) and auto's.
    fprintf(out, "fn\tfoldAndSpansFlat\t%s\n",
            rpJoin(foldAndSpansFlat(text, false, false, false)).c_str());
    fprintf(out, "fn\tfoldAndSpansFlat/singleStops\t%s\n",
            rpJoin(foldAndSpansFlat(text, true, false, false)).c_str());

    rpCurrentFunction = "chunksSpansFlat";
    // 11. chunksSpansFlat -- one real chunk (type 1, a Latin piece), which is
    //     the shape processDirect hands it.
    {
        // THE REAL CHUNKS of the utterance, from the app's own segmenter, not a
        // single chunk invented here. sentenceEndBetween lives on this list --
        // nameSharedSentences asks it about words in different chunks -- and on
        // one text it can only ever answer false, which is what the first
        // recording of this window measured: 1,752 records, every one of them
        // "no sentence end". A window that can only say false is not a test.
        std::vector<ChunkResult> chunks = buildMixChunks(
            std::vector<std::string>(1, text), "", "", ReadingModes(), "", 0, false);
        if (chunks.empty()) { chunks.resize(1); chunks[0].type = 1; chunks[0].text = text; }

        rpCurrentFunction = "sentenceEndBetween";
        // 4. sentenceEndBetween -- between the last run of one chunk and the
        //    first run of the next, as nameSharedSentences asks it.
        {
            std::vector<SpanText> texts(chunks.size());
            for (size_t i = 0; i < chunks.size(); i++) {
                texts[i].text = &chunks[i].text;
                if (chunks[i].type < 0 || chunks[i].type > 2 || chunks[i].text.empty()) continue;
                texts[i].named = true;
                scanScriptRuns(chunks[i].text, texts[i].runs);
            }
            // EVERY PAIR, not just neighbours. nameSharedSentences asks this
            // about words in any two chunks of the utterance, and a sentence end
            // between two non-adjacent chunks is the case where it can say yes:
            // a middle chunk (a punctuation chunk, say) holds the full stop.
            // Pairing only neighbours recorded 1,752 answers of "no", which is a
            // window that can only say one thing.
            std::string bits;
            std::vector<size_t> named;
            for (size_t i = 0; i < texts.size(); i++)
                if (texts[i].named && !texts[i].runs.empty()) named.push_back(i);
            for (size_t x = 0; x < named.size(); x++)
                for (size_t y = x + 1; y < named.size(); y++)
                    bits += sentenceEndBetween(texts, named[x], texts[named[x]].runs.size() - 1,
                                               named[y], 0) ? '1' : '0';
            fprintf(out, "fn\tsentenceEndBetween\t%s\n", bits.empty() ? "-" : bits.c_str());
        }
        // Both shapes the app asks for: processDirect's (singleStops false) and
        // auto's (true), where a one-unit chunk is answered without spans. The
        // gate found the second one missing: the window could not fail on a
        // branch the corpus never recorded.
        for (int singleStops = 0; singleStops <= 1; singleStops++) {
            const std::vector<std::vector<std::string>> out2 = chunksSpansFlat(chunks, singleStops != 0);
            std::string s;
            for (size_t i = 0; i < out2.size(); i++) {
                if (i) s += '\x1e';
                s += rpJoin(out2[i]);
            }
            fprintf(out, "fn\tchunksSpansFlat%s\t%s\n", singleStops ? "/singleStops" : "",
                    s.empty() ? "-" : s.c_str());
        }
    }

    // 12. detectWindowed -- the windowed detector, which nothing recorded until
    //     2026-12-25: the span walk's eleven functions were all the corpus held,
    //     so a port of this had no oracle at all. Its answer AND its log line are
    //     recorded: the log is what the app shows, and a port that answers right
    //     with the wrong log is a port that changed what the user sees.
    //
    //     The fallbacks are "" and disableAdvanced is false -- the neutral shape,
    //     the same empty fallbacks buildMixChunks is given above. A case whose
    //     reading settings ask for a fallback voice is NOT covered by this
    //     record, and the window says so.
    rpCurrentFunction = "detectWindowed";
    {
        std::vector<jchar> units;
        for (size_t i = 0; i < text.size();) {
            int used = 0;
            int32_t cp = utf8ToCodepoint((const unsigned char*)text.data() + i, used);
            if (used <= 0) { used = 1; cp = 0xFFFD; }
            if (cp >= 0x10000) {
                cp -= 0x10000;
                units.push_back((jchar)(0xD800 + (cp >> 10)));
                units.push_back((jchar)(0xDC00 + (cp & 0x3FF)));
            } else units.push_back((jchar)cp);
            i += (size_t)used;
        }
        std::string log;
        const std::string result = detectWindowed(units.empty() ? nullptr : units.data(),
                                                  (int)units.size(), "", "", false, &log);
        fprintf(out, "fn\tdetectWindowed\t%s\n", result.empty() ? "-" : rpEscape(result).c_str());
        fprintf(out, "fn\tdetectWindowed/log\t%s\n", log.empty() ? "-" : rpEscape(log).c_str());
    }

    // 13. processDirect -- the record array the service actually reads (2026-12-25).
    //
    // WHY IT NEEDS ITS OWN WINDOW. chunksSpansFlat records the fold and the span
    // triples for the chunks it is HANDED. processDirect builds the chunks itself
    // from the utterance, decides which of them are detected, and writes the array
    // the service reads: a count, then type / the retired kind field / language /
    // text, and then the fold and the triples for a detected chunk. None of that
    // was ever recorded, so a port of it had no oracle at all -- the same gap
    // detectWindowed had.
    //
    // THE READING SETTINGS ARE SET FIRST, and that is not incidental. processDirect
    // reads them and the recorder never sets them, so the default is detect=false:
    // a window recorded without this would capture the segmenter's output only,
    // never the span walk, and would look like a full record of a configuration the
    // app never uses. Detection on, quick stops off, advanced detection on.
    // The env recorder.cpp built and published: this file is part of the CORE
    // translation unit, which has none of its own.
    extern JNIEnv* rpEnv;
    rpCurrentFunction = "processDirect";
    {
        jclass strClass = rpEnv->FindClass("java/lang/String");
        jobjectArray jCodes = rpEnv->NewObjectArray(7, strClass, nullptr);
        const char* codes[7] = {"en-IN", "hi-IN", "mix", "num", "punct", "emoji", "neutral"};
        for (int i = 0; i < 7; i++) rpEnv->SetObjectArrayElement(jCodes, i, rpEnv->NewStringUTF(codes[i]));
        jint vals[10] = {1, 1, 1, 1, 1, 3, 1, 0, 1, 0};
        jintArray jVals = rpEnv->NewIntArray(10);
        rpEnv->SetIntArrayRegion(jVals, 0, 10, vals);
        Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setReadingSettings(rpEnv, nullptr, jCodes, jVals);

        jstring jText = rpEnv->NewStringUTF(text.c_str());
        jobjectArray records = Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_processDirect(rpEnv, nullptr, jText);
        const jsize count = records ? rpEnv->GetArrayLength(records) : 0;
        fprintf(out, "fn\tprocessDirect/count\t%d\n", (int)count);
        for (jsize i = 0; i < count; i++) {
            jstring one = (jstring)rpEnv->GetObjectArrayElement(records, i);
            std::string field;
            if (one) {
                const jsize len = rpEnv->GetStringUTFLength(one);
                std::vector<char> buf((size_t)len + 1, 0);
                rpEnv->GetStringUTFRegion(one, 0, rpEnv->GetStringLength(one), buf.data());
                field.assign(buf.data(), (size_t)len);
            }
            fprintf(out, "fn\tprocessDirect/%d\t%s\n", (int)i, rpEscape(field).c_str());
        }
        rpEnv->DeleteLocalRef(jText);
    }

    // 14. processDirect with DETECTION OFF -- the other shape of the same array
    // (2026-12-25).
    //
    // WHY IT IS A SECOND WINDOW AND NOT A FLAG ON THE FIRST. The window above is
    // recorded with the app's detection ON, which is the configuration the service
    // runs; a record of any other setting has to say which setting it holds, or
    // the next reader takes one for the other. This block sets detect=0 and
    // changes nothing else, so the only difference between the two arrays is the
    // one being measured: the same chunks, and no fold and no spans attached.
    //
    // IT ALSO COVERS THE DUAL PATH. dual mode builds the chunks with isDual=true
    // and writes no extras for them either, so an array with no extras is one
    // shape whichever setting produced it.
    //
    // IT ASKS CLD2 NOTHING: the core skips chunksSpansFlat entirely when detection
    // is off, so this window cannot move another window's answers and writes no
    // ScriptContext.
    rpCurrentFunction = "processDirectOff";
    {
        jclass strClass = rpEnv->FindClass("java/lang/String");
        jobjectArray jCodes = rpEnv->NewObjectArray(7, strClass, nullptr);
        const char* codes[7] = {"en-IN", "hi-IN", "mix", "num", "punct", "emoji", "neutral"};
        for (int i = 0; i < 7; i++) rpEnv->SetObjectArrayElement(jCodes, i, rpEnv->NewStringUTF(codes[i]));
        // THE SAME TEN VALUES AS THE WINDOW ABOVE WITH ONE CHANGED: values[8] is
        // detect, and it is 0 here. Everything else -- mode mix, both fallbacks,
        // the three specific languages, the neutral default and type, smartNumber
        // on with group size 3, advanced detection on, quick stops off -- is
        // identical, so the chunk list is the same list.
        jint vals[10] = {1, 1, 1, 1, 1, 3, 1, 0, 0, 0};
        jintArray jVals = rpEnv->NewIntArray(10);
        rpEnv->SetIntArrayRegion(jVals, 0, 10, vals);
        Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setReadingSettings(rpEnv, nullptr, jCodes, jVals);

        jstring jText = rpEnv->NewStringUTF(text.c_str());
        jobjectArray records = Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_processDirect(rpEnv, nullptr, jText);
        const jsize count = records ? rpEnv->GetArrayLength(records) : 0;
        fprintf(out, "fn\tprocessDirectOff/count\t%d\n", (int)count);
        for (jsize i = 0; i < count; i++) {
            jstring one = (jstring)rpEnv->GetObjectArrayElement(records, i);
            std::string field;
            if (one) {
                const jsize len = rpEnv->GetStringUTFLength(one);
                std::vector<char> buf((size_t)len + 1, 0);
                rpEnv->GetStringUTFRegion(one, 0, rpEnv->GetStringLength(one), buf.data());
                field.assign(buf.data(), (size_t)len);
            }
            fprintf(out, "fn\tprocessDirectOff/%d\t%s\n", (int)i, rpEscape(field).c_str());
        }
        rpEnv->DeleteLocalRef(jText);
    }
}

// The CLD2 answers this case asked for, deduplicated in first-use order: the
// same (bytes, hint) asked twice is one answer, and the corpus would only say
// it twice.
void rp_calls(FILE* out) {
    std::map<std::string, size_t> seen;
    for (size_t i = 0; i < Replay::calls.size(); i++) {
        const Replay::Call& c = Replay::calls[i];
        const std::string key = std::to_string(c.shape) + "|" + std::to_string(c.hint) + "|" + c.bytes;
        if (!seen.insert(std::make_pair(key, i)).second) continue;
        fprintf(out, "call\t%d\t%d\t%s\t%s\t%s,%s,%s\t%d,%d,%d\t%.9f,%.9f,%.9f\t%d\t%d\n",
                c.shape, c.hint, rpEscape(c.bytes).c_str(), rpCode(c.summary).c_str(),
                rpCode(c.lang3[0]).c_str(), rpCode(c.lang3[1]).c_str(), rpCode(c.lang3[2]).c_str(),
                c.percent3[0], c.percent3[1], c.percent3[2],
                c.score3[0], c.score3[1], c.score3[2], c.textBytes, (int)c.reliable);
    }
}

}  // extern "C"
