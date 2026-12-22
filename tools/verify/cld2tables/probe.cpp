// The app's own CLD2 calls, over every line of the corpus, with every field
// the app can read. Two builds of this probe -- one with CLD2 as it ships, one
// with a table emptied or swapped -- must print the same text; run.sh diffs
// them and reports where they part.
//
// The three call shapes are the three in app/src/main/cpp/tts_engine_core.cpp,
// copied field for field:
//
//   unit    cld2Unit (tts_engine_core.cpp:2952) -- ExtDetectLanguageSummary
//           with is_plain_text, no tld hint, UNKNOWN_ENCODING and the
//           per-script hint, flags 0x4000. Run with no hint and with one
//           language hint for each of five scripts, because cld2HintedScore
//           (2990) asks the same question with a single language.
//   win     detectWindowLangUncached (2185) -- DetectLanguageSummaryV2 with
//           is_plain_text false, an empty tld hint, encoding 0, plus_one
//           UNKNOWN and allow_extended_lang, flags 0x4000: the 64-character
//           window path.
//
// Everything CLD2 returns is printed, not just the language: the app reads
// percent3 (2687, 3030 drop candidates under 1%), score3 (the hinted score)
// and is_reliable (3246, 3267 decide "sure"), so a table that moves only one
// of those still moves the app.
#include <cstdio>
#include <string>
#include <iostream>

#include "compact_lang_det.h"
#include "compact_lang_det_impl.h"
#include "encodings.h"

namespace {

std::string unescape(const std::string& in) {
  std::string t;
  for (size_t k = 0; k < in.size(); ++k) {
    if (in[k] == '\\' && k + 1 < in.size()) {
      char c = in[++k];
      if (c == 'n') t += '\n';
      else if (c == 't') t += '\t';
      else if (c == '0') t += '\0';
      else if (c == '\\') t += '\\';
      else { t += '\\'; t += c; }
    } else {
      t += in[k];
    }
  }
  return t;
}

void unit(const std::string& text, CLD2::Language hint) {
  CLD2::CLDHints hints = {nullptr, nullptr, CLD2::UNKNOWN_ENCODING, hint};
  CLD2::Language lang3[3];
  int percent3[3];
  double score3[3];
  int textBytes = 0;
  bool reliable = false;
  CLD2::Language summary = CLD2::ExtDetectLanguageSummary(
      text.data(), (int)text.size(), true, &hints, 0x4000,
      lang3, percent3, score3, nullptr, &textBytes, &reliable);
  printf(" unit%s %s %s|%s|%s %d,%d,%d %.9f,%.9f,%.9f %d %d",
         hint == CLD2::UNKNOWN_LANGUAGE ? "" : "+hint",
         CLD2::LanguageCode(summary),
         CLD2::LanguageCode(lang3[0]), CLD2::LanguageCode(lang3[1]),
         CLD2::LanguageCode(lang3[2]),
         percent3[0], percent3[1], percent3[2],
         score3[0], score3[1], score3[2], (int)reliable, textBytes);
}

void window(const std::string& text) {
  CLD2::CLDHints hints = {nullptr, "", 0, CLD2::UNKNOWN_LANGUAGE};
  CLD2::Language lang3[3];
  int percent3[3];
  double score3[3];
  int textBytes = 0;
  bool reliable = false;
  CLD2::DetectLanguageSummaryV2(text.data(), (int)text.size(), false, &hints,
                                true, 0x4000, CLD2::UNKNOWN_LANGUAGE,
                                lang3, percent3, score3, nullptr, &textBytes,
                                &reliable);
  printf(" win %s|%s|%s %d,%d,%d %.9f,%.9f,%.9f %d %d",
         CLD2::LanguageCode(lang3[0]), CLD2::LanguageCode(lang3[1]),
         CLD2::LanguageCode(lang3[2]),
         percent3[0], percent3[1], percent3[2],
         score3[0], score3[1], score3[2], (int)reliable, textBytes);
}

}  // namespace

int main() {
  std::string line;
  long n = 0;
  while (std::getline(std::cin, line)) {
    std::string text = unescape(line);
    printf("%ld", n);
    unit(text, CLD2::UNKNOWN_LANGUAGE);
    printf(" |");
    unit(text, CLD2::ENGLISH);
    printf(" |");
    unit(text, CLD2::HINDI);
    printf(" |");
    unit(text, CLD2::CHINESE);
    printf(" |");
    unit(text, CLD2::RUSSIAN);
    printf(" |");
    unit(text, CLD2::ARABIC);
    printf(" |");
    window(text);
    printf("\n");
    ++n;
  }
  return 0;
}
