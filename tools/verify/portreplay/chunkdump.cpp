// The native chunk list, one line per chunk, for the port's window to compare
// against its own chunker. Built from the same core slice the segmenter harness
// uses (make_core_inc.py --until buildMixChunks), so it is the app's own
// buildMixChunks and not a copy of it.
//
//   chunkdump <corpus>   > chunks.tsv
//
// Output: chunk <case> <type> <escaped text>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include "core.inc"

static std::string unescape(const std::string& in) {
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

static std::string escape(const std::string& in) {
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

int main(int argc, char** argv) {
    if (argc != 2) { fprintf(stderr, "usage: chunkdump <corpus>\n"); return 2; }
    FILE* f = fopen(argv[1], "rb");
    if (!f) { fprintf(stderr, "chunkdump: cannot read %s\n", argv[1]); return 2; }
    std::string line;
    int ch;
    std::vector<std::vector<std::string>> cases;   // {n, hints, text}
    while (true) {
        line.clear();
        while ((ch = fgetc(f)) != EOF && ch != '\n') line += (char)ch;
        if (ch == EOF && line.empty()) break;
        std::vector<std::string> fl;
        std::string cur;
        for (size_t i = 0; i <= line.size(); i++) {
            if (i == line.size() || line[i] == '\t') { fl.push_back(cur); cur.clear(); }
            else cur += line[i];
        }
        if (!fl.empty() && fl[0] == "case" && fl.size() >= 4) {
            cases.push_back({fl[1], fl[2], fl[3]});
        }
        if (ch == EOF) break;
    }
    fclose(f);
    for (auto& c : cases) {
        const std::string text = unescape(c[2]);
        std::vector<std::string> sentences{text};
        ReadingModes modes;
        auto chunks = buildMixChunks(sentences, "", "", modes, "", 0, false);
        if (chunks.empty()) {
            ChunkResult one; one.lang = ""; one.text = text; one.type = 1;
            chunks.push_back(one);
        }
        for (auto& k : chunks)
            printf("chunk\t%s\t%d\t%s\n", c[0].c_str(), k.type, escape(k.text).c_str());
    }
    return 0;
}
