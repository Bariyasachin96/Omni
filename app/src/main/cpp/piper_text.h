/*
 * WHAT A PIPER VOICE IS HANDED, BEFORE eSpeak NG SEES IT (owner, 2026-12-22:
 * "Hindi aur English theek se bole").
 *
 * A Piper voice reads eSpeak NG's phonemes (piper_bridge.c), so anything eSpeak
 * gets wrong here is heard: there is no engine afterwards to repair it. Three
 * things were measured on the real pipeline (tools/verify/speechtext, which
 * prints the IPA of the app's own chunks through eSpeak NG at the commit the
 * APK carries) and are fixed here, in the text, where they belong:
 *
 * 1. AN ABBREVIATION'S FULL STOP ENDS THE SENTENCE.
 *    "डॉ. शर्मा आए।" -- eSpeak reads the mark as a full stop: it says "ḍo", ends
 *    the sentence and starts "शर्मा आए" as a new one, so a name is read as a
 *    sentence of its own. "कि.मी." is worse: "kɪ" and "mi" as two sentences.
 *    English is the same shape: "No. 5" is "no" + a full stop + "five", "Rd."
 *    is the letters R D, and even "Dr." -- which eSpeak does pronounce -- ends
 *    the sentence after it. Each one is expanded to the word it stands for and
 *    the mark goes with it, so the sentence keeps going.
 *
 * 2. A NUMERIC DATE IS READ AS THE WORD "SLASH".
 *    "तारीख 22/12/2026 है।" comes out as "bāis (en)slˈaʃ(hi) bārah (en)slˈaʃ(hi)
 *    do hajār chhabbīs" -- the separators are read as English words inside a
 *    Hindi sentence, and nothing says it is a date. dd/mm/yyyy, dd-mm-yyyy,
 *    dd.mm.yyyy and yyyy-mm-dd become day, month name, year in the script the
 *    text is already in.
 *
 * 3. "₹" IS SILENT, AND eSPEAK'S HINDI DECIMAL IS WRONG.
 *    "₹500" is read "pाँch sau" -- the amount loses its currency. And eSpeak's
 *    own decimal word for Hindi comes out "dəsəmlo" instead of "दशमलव"
 *    (dʌʃəmˌələʋ), which the written word gets right.
 *
 * WHAT IS DELIBERATELY NOT HERE. Nothing is rewritten that eSpeak already reads
 * correctly: "$500" is "five hundred dollars", "£500" is "five hundred pounds",
 * "12.5" in English is "twelve point five", "10:30" is "ten thirty", "1,00,000"
 * is "ek lakh" (Hindi) and "one hundred thousand" (English), "%" is "percent",
 * and a danda ends a sentence properly. An entry is added only with the IPA
 * beside it that shows eSpeak getting it wrong.
 *
 * WHAT IT CANNOT SEE. A chunk arrives here already cut by language and by
 * punctuation (the segmenter's own output), so the rules work on one chunk of
 * text and never need the utterance around it. A trailing full stop is kept
 * when the abbreviation is the last thing in the text, because there it IS the
 * sentence end.
 *
 * Pure C, no JNI and no eSpeak: piper_bridge.c includes it, and
 * tools/verify/speechtext compiles it as it is.
 */
#ifndef EASYVOICE_PIPER_TEXT_H
#define EASYVOICE_PIPER_TEXT_H

#include <stddef.h>
#include <stdio.h>      /* snprintf, for a date written out */
#include <string.h>
#include <stdlib.h>

/* ---- UTF-8, only as much as these rules need --------------------------- */

/* Byte length of the code point starting at s (1..4); 1 for a stray byte. */
static size_t pt_cp_len(const char* s, size_t n) {
    unsigned char c = (unsigned char) s[0];
    size_t len = (c < 0x80) ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : (c >> 3) == 0x1E ? 4 : 1;
    if (len > n) len = 1;
    return len;
}

/* Devanagari is U+0900..U+097F: E0 A4 xx or E0 A5 xx. */
static int pt_is_devanagari_at(const char* s, size_t n) {
    return n >= 3 && (unsigned char) s[0] == 0xE0 &&
           ((unsigned char) s[1] == 0xA4 || (unsigned char) s[1] == 0xA5);
}

/* The code point at s (n bytes available), or -1 when the bytes are not a
 * well-formed sequence: the tests below are on code points, not on bytes. */
static int pt_codepoint_at(const char* s, size_t n) {
    unsigned char c = (unsigned char) s[0];
    size_t len = pt_cp_len(s, n);
    if (c < 0x80) return (int) c;
    if (len < 2) return -1;
    int value = (int) (c & (0xFF >> (len + 1)));
    for (size_t i = 1; i < len; i++) {
        unsigned char next = (unsigned char) s[i];
        if ((next & 0xC0) != 0x80) return -1;
        value = (value << 6) | (next & 0x3F);
    }
    return value;
}

/* A letter, which is what "the nearest letter" and "a word starts here" both
 * mean. NOT "a non-ASCII byte": a danda (U+0964), the Devanagari abbreviation
 * sign (U+0970), an em dash (U+2014) or a quote (U+201C) all end a word, and
 * counting one as a letter left an abbreviation right after it unexpanded --
 * "है।डॉ. शर्मा" and "—डॉ. शर्मा" were the two shapes that showed it. */
static int pt_is_letter_at(const char* s, size_t n) {
    unsigned char c = (unsigned char) s[0];
    if (c < 0x80) return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    int cp = pt_codepoint_at(s, n);
    if (cp < 0) return 0;
    if (cp == 0x0964 || cp == 0x0965 || cp == 0x0970) return 0;   /* danda, double danda, abbreviation sign */
    if (cp >= 0x2000 && cp <= 0x206F) return 0;                   /* general punctuation: dashes, quotes, ellipsis */
    if (cp >= 0x20A0 && cp <= 0x20CF) return 0;                   /* currency signs */
    if (cp >= 0x2E00 && cp <= 0x2E7F) return 0;                   /* supplemental punctuation */
    if (cp >= 0x3000 && cp <= 0x303F) return 0;                   /* CJK punctuation: 。、etc */
    if (cp >= 0x00A0 && cp <= 0x00BF && cp != 0x00AA && cp != 0x00B5 && cp != 0x00BA) return 0;
    return 1;   /* another script's letter */
}

static int pt_is_digit(char c) { return c >= '0' && c <= '9'; }

/* The script a date or a currency sign is read in: the nearest letter before
 * it, else the nearest after it, else Latin. */
static int pt_devanagari_context(const char* s, size_t n, size_t at) {
    size_t i = at;
    while (i > 0) {
        size_t len = 1;
        size_t j = i - 1;
        while (j > 0 && ((unsigned char) s[j] & 0xC0) == 0x80) j--;
        len = i - j;
        if (pt_is_letter_at(s + j, len)) return pt_is_devanagari_at(s + j, len);
        i = j;
    }
    i = at;
    while (i < n) {
        size_t len = pt_cp_len(s + i, n - i);
        if (pt_is_letter_at(s + i, n - i)) return pt_is_devanagari_at(s + i, n - i);
        i += len;
    }
    return 0;
}

/* ---- the tables -------------------------------------------------------- */

/* How a following word may look for an entry to apply. */
#define PT_ANY 0        /* always */
#define PT_CAPITAL 1    /* the next word starts with a capital: "St. Mary" */
#define PT_DIGIT 2      /* the next thing is a number: "No. 5" */

struct pt_abbrev { const char* from; const char* to; int needs; };

/* Devanagari first: the owner's language, and the one where a stem is not a
 * word of its own, so an abbreviation read as a stem is never a near miss.
 * "कि." alone is the common word "that", which is why the multi-part forms are
 * matched as a whole ("कि.मी.") rather than stem by stem. */
static const struct pt_abbrev pt_abbrevs[] = {
    {"कि.मी.", "किलोमीटर", PT_ANY},
    {"कि॰मी॰", "किलोमीटर", PT_ANY},
    {"कि.ग्रा.", "किलोग्राम", PT_ANY},
    {"कि॰ग्रा॰", "किलोग्राम", PT_ANY},
    {"डॉ.", "डॉक्टर", PT_ANY},
    {"डॉ॰", "डॉक्टर", PT_ANY},
    {"प्रो.", "प्रोफेसर", PT_ANY},
    {"प्रो॰", "प्रोफेसर", PT_ANY},
    {"नं.", "नंबर", PT_ANY},
    {"नं॰", "नंबर", PT_ANY},
    {"पृ.", "पृष्ठ", PT_ANY},
    {"पृ॰", "पृष्ठ", PT_ANY},
    {"ई.", "ईस्वी", PT_ANY},
    {"ई॰", "ईस्वी", PT_ANY},
    {"कु.", "कुमारी", PT_ANY},
    {"कु॰", "कुमारी", PT_ANY},
    /* English. Each one is here because the IPA showed eSpeak getting it
     * wrong, not because a style guide would expand it. */
    {"Mr.", "Mister", PT_CAPITAL},
    {"Mrs.", "Misses", PT_CAPITAL},
    {"Dr.", "Doctor", PT_CAPITAL},
    {"Prof.", "Professor", PT_CAPITAL},
    {"St.", "Saint", PT_CAPITAL},
    {"Rd.", "Road", PT_ANY},
    {"Ave.", "Avenue", PT_ANY},
    {"No.", "Number", PT_DIGIT},
    {"e.g.", "for example", PT_ANY},
    {"i.e.", "that is", PT_ANY},
    {"etc.", "et cetera", PT_ANY},
    {"vs.", "versus", PT_ANY},
    {"Ltd.", "Limited", PT_CAPITAL},
    {"Pvt.", "Private", PT_CAPITAL},
};

static const char* const pt_months_en[12] = {
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December"
};
static const char* const pt_months_hi[12] = {
    "जनवरी", "फ़रवरी", "मार्च", "अप्रैल", "मई", "जून",
    "जुलाई", "अगस्त", "सितंबर", "अक्टूबर", "नवंबर", "दिसंबर"
};

/* ---- the rewrite ------------------------------------------------------- */

/* A growable byte buffer; nothing here is on a hot path, but a text can be a
 * whole notification, so it grows by doubling instead of counting first. */
struct pt_buf { char* data; size_t len, cap; int failed; };

static void pt_put(struct pt_buf* b, const char* s, size_t n) {
    if (b->failed) return;
    if (b->len + n + 1 > b->cap) {
        size_t cap = b->cap ? b->cap : 64;
        while (cap < b->len + n + 1) cap *= 2;
        char* grown = (char*) realloc(b->data, cap);
        if (!grown) { b->failed = 1; return; }
        b->data = grown; b->cap = cap;
    }
    memcpy(b->data + b->len, s, n);
    b->len += n;
    b->data[b->len] = 0;
}
static void pt_puts(struct pt_buf* b, const char* s) { pt_put(b, s, strlen(s)); }

static int pt_at_word_start(const char* s, size_t at) {
    if (at == 0) return 1;
    size_t j = at - 1;
    while (j > 0 && ((unsigned char) s[j] & 0xC0) == 0x80) j--;
    unsigned char c = (unsigned char) s[j];
    if (c < 0x80) return !((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9'));
    return !pt_is_letter_at(s + j, at - j);
}

/* The next non-space code point after `at`: 1 when it is a capital A-Z. */
static int pt_next_is_capital(const char* s, size_t n, size_t at) {
    size_t i = at;
    while (i < n && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n')) i++;
    return i < n && s[i] >= 'A' && s[i] <= 'Z';
}
static int pt_next_is_digit(const char* s, size_t n, size_t at) {
    size_t i = at;
    while (i < n && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n')) i++;
    return i < n && pt_is_digit(s[i]);
}

/* A number at `at`: its value and how many digits it took, or -1. */
static int pt_number(const char* s, size_t n, size_t at, int* digits) {
    int value = 0, count = 0;
    size_t i = at;
    while (i < n && pt_is_digit(s[i]) && count < 4) { value = value * 10 + (s[i] - '0'); i++; count++; }
    *digits = count;
    return count == 0 ? -1 : value;
}

/* dd/mm/yyyy, dd-mm-yyyy, dd.mm.yyyy and yyyy-mm-dd at `at`: the length of the
 * date, or 0. Written out as day, month name, year. The year must be four
 * digits -- "3/4" is a fraction, "10-12" a range, and neither is a date. */
static size_t pt_date(const char* s, size_t n, size_t at, char* out, size_t outLen) {
    int d1 = 0, d2 = 0;
    int first = pt_number(s, n, at, &d1);
    if (first < 0 || d1 > 4) return 0;
    size_t i = at + (size_t) d1;
    if (i >= n || (s[i] != '/' && s[i] != '-' && s[i] != '.')) return 0;
    char sep = s[i];
    i++;
    int second = pt_number(s, n, i, &d2);
    if (second < 0) return 0;
    i += (size_t) d2;
    if (i >= n || s[i] != sep) return 0;
    i++;
    int d3 = 0;
    int third = pt_number(s, n, i, &d3);
    if (third < 0) return 0;
    i += (size_t) d3;
    /* Not glued to more digits or to a letter on either side. */
    if (i < n && (pt_is_digit(s[i]) || s[i] == sep)) return 0;
    if (at > 0 && pt_is_digit(s[at - 1])) return 0;

    int day, month, year;
    if (d1 == 4 && d3 <= 2) {                 /* yyyy-mm-dd */
        year = first; month = second; day = third;
    } else if (d3 == 4) {                     /* dd/mm/yyyy */
        day = first; month = second; year = third;
    } else {
        return 0;
    }
    if (day < 1 || day > 31 || month < 1 || month > 12 || year < 1000) return 0;

    const char* name = pt_devanagari_context(s, n, at) ? pt_months_hi[month - 1] : pt_months_en[month - 1];
    int written = snprintf(out, outLen, "%d %s %d", day, name, year);
    if (written <= 0 || (size_t) written >= outLen) return 0;
    return i - at;
}

/* The text prepared for a Piper voice: the input with the rules above applied.
 * Returns a malloc'd string the caller frees, or NULL when nothing changed (the
 * common case: no full stop, no currency sign, no Devanagari abbreviation mark). */
static char* piper_prepare_text(const char* text) {
    if (text == NULL) return NULL;
    size_t n = strlen(text);
    int may_change = 0;
    for (size_t i = 0; i < n; i++) {
        unsigned char c = (unsigned char) text[i];
        /* A full stop (an abbreviation or a decimal), a date's separators, the
         * rupee sign (E2 82 B9) and a Devanagari lead byte -- which is where the
         * abbreviation sign ॰ (E0 A5 B0) and every Hindi abbreviation live. */
        if (c == '.' || c == '/' || c == '-' || c == 0xE2 || c == 0xE0) { may_change = 1; break; }
    }
    if (!may_change) return NULL;

    struct pt_buf b;
    b.data = NULL; b.len = 0; b.cap = 0; b.failed = 0;
    pt_put(&b, "", 0);
    if (b.failed) return NULL;

    size_t i = 0;
    int changed = 0;
    while (i < n) {
        /* 1. A date. */
        if (pt_is_digit(text[i]) && pt_at_word_start(text, i)) {
            char date[96];
            size_t used = pt_date(text, n, i, date, sizeof date);
            if (used > 0) { pt_puts(&b, date); i += used; changed = 1; continue; }
        }
        /* 2. ₹, with or without a space, before a number or alone. */
        if ((unsigned char) text[i] == 0xE2 && i + 2 < n &&
            (unsigned char) text[i + 1] == 0x82 && (unsigned char) text[i + 2] == 0xB9) {
            int devanagari = pt_devanagari_context(text, n, i);
            size_t after = i + 3;
            while (after < n && text[after] == ' ') after++;
            if (after < n && pt_is_digit(text[after])) {
                /* The number first, then the currency: "500 रुपये". The digits
                 * are left as digits so the language's own number reading
                 * (1,00,000 -> "ek lakh") still applies. */
                size_t end = after;
                while (end < n && (pt_is_digit(text[end]) || text[end] == ',' || text[end] == '.')) end++;
                pt_put(&b, text + after, end - after);
                pt_put(&b, " ", 1);
                pt_puts(&b, devanagari ? "रुपये" : "rupees");
                i = end;
            } else {
                pt_puts(&b, devanagari ? "रुपये" : "rupees");
                i += 3;
            }
            changed = 1;
            continue;
        }
        /* 3. An abbreviation. Longest match wins, and only at a word start. */
        if (pt_at_word_start(text, i)) {
            size_t bestLen = 0;
            const struct pt_abbrev* best = NULL;
            for (size_t k = 0; k < sizeof(pt_abbrevs) / sizeof(pt_abbrevs[0]); k++) {
                size_t fromLen = strlen(pt_abbrevs[k].from);
                if (fromLen <= bestLen || i + fromLen > n) continue;
                if (memcmp(text + i, pt_abbrevs[k].from, fromLen) != 0) continue;
                best = &pt_abbrevs[k];
                bestLen = fromLen;
            }
            if (best != NULL) {
                size_t end = i + bestLen;
                int ok = 1;
                if (best->needs == PT_CAPITAL) ok = pt_next_is_capital(text, n, end);
                else if (best->needs == PT_DIGIT) ok = pt_next_is_digit(text, n, end);
                if (ok) {
                    pt_puts(&b, best->to);
                    /* The mark that was there is gone; if the abbreviation was
                     * the last thing in the text it WAS the sentence end. */
                    size_t rest = end;
                    while (rest < n && (text[rest] == ' ' || text[rest] == '\t' || text[rest] == '\n')) rest++;
                    if (rest >= n) pt_put(&b, ".", 1);
                    i = end;
                    changed = 1;
                    continue;
                }
            }
        }
        /* 4. A decimal in Devanagari text: eSpeak's own word for the point is
         * "dəsəmlo"; the written word is read correctly. */
        if (pt_is_digit(text[i]) && pt_at_word_start(text, i) && pt_devanagari_context(text, n, i)) {
            int leftDigits = 0, rightDigits = 0;
            size_t j = i;
            while (j < n && pt_is_digit(text[j])) j++;
            leftDigits = (int) (j - i);
            if (j + 1 < n && text[j] == '.' && pt_is_digit(text[j + 1])) {
                size_t k = j + 1;
                while (k < n && pt_is_digit(text[k])) k++;
                rightDigits = (int) (k - (j + 1));
                if (leftDigits > 0 && rightDigits > 0 && !(k < n && pt_is_digit(text[k]))) {
                    pt_put(&b, text + i, (size_t) leftDigits);
                    pt_puts(&b, " दशमलव ");
                    pt_put(&b, text + j + 1, (size_t) rightDigits);
                    i = k;
                    changed = 1;
                    continue;
                }
            }
        }
        size_t len = pt_cp_len(text + i, n - i);
        pt_put(&b, text + i, len);
        i += len;
    }
    if (b.failed || !changed) { free(b.data); return NULL; }
    return b.data;
}

#endif  /* EASYVOICE_PIPER_TEXT_H */
