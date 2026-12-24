/*
 * The eSpeak NG half of the inbuilt Piper voices (owner, 2026-11-25).
 *
 * A Piper voice is a neural network that reads PHONEMES, and the phonemes it
 * was trained on are eSpeak NG's IPA. This file is the whole bridge, and it is
 * a transcription of Piper's own one -- OHF-Voice/piper1-gpl
 * src/piper/espeakbridge.c, read 2026-11-25 -- in JNI instead of Python:
 *
 *   initialize(dir)   espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, dir, 0),
 *                     ONCE per data directory (a second call frees and reloads
 *                     the phoneme tables while the voice still points into the
 *                     old ones -- Piper's own comment)
 *   set_voice(name)   espeak_SetVoiceByName
 *   get_phonemes(t)   espeak_TextToPhonemesWithTerminator(&t, espeakCHARS_AUTO,
 *                     espeakPHONEMES_IPA, &terminator) until t is NULL, each
 *                     clause with its terminator (. ? ! , : ;) and whether it
 *                     ends a sentence
 *
 * and one of our own, espeakCompile: the data's dictionaries compiled on the
 * phone from their sources, once (see it below), with espeakCompileStatus and
 * espeakCompileMessage carrying what a refused compile said.
 *
 * Text goes in and phonemes come out as UTF-8 BYTES, never through
 * NewStringUTF/GetStringUTFChars: JNI's modified UTF-8 writes a character above
 * U+FFFF as two 3-byte halves, which eSpeak's UTF-8 reader would not decode.
 *
 * eSpeak NG keeps global state, so every call holds one mutex; the Kotlin side
 * also calls it from one thread only.
 *
 * GPL-3.0-or-later, as eSpeak NG is (see CLAUDE.md, the Piper sections).
 */
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <espeak-ng/espeak_ng.h>
#include <espeak-ng/speak_lib.h>

/* Piper's own values (espeakbridge.c), which are eSpeak NG's clause flags. */
#define CLAUSE_INTONATION_FULL_STOP 0x00000000
#define CLAUSE_INTONATION_COMMA 0x00001000
#define CLAUSE_INTONATION_QUESTION 0x00002000
#define CLAUSE_INTONATION_EXCLAMATION 0x00003000
#define CLAUSE_TYPE_CLAUSE 0x00040000
#define CLAUSE_TYPE_SENTENCE 0x00080000
#define CLAUSE_PERIOD (40 | CLAUSE_INTONATION_FULL_STOP | CLAUSE_TYPE_SENTENCE)
#define CLAUSE_COMMA (20 | CLAUSE_INTONATION_COMMA | CLAUSE_TYPE_CLAUSE)
#define CLAUSE_QUESTION (40 | CLAUSE_INTONATION_QUESTION | CLAUSE_TYPE_SENTENCE)
#define CLAUSE_EXCLAMATION (45 | CLAUSE_INTONATION_EXCLAMATION | CLAUSE_TYPE_SENTENCE)
#define CLAUSE_COLON (30 | CLAUSE_INTONATION_FULL_STOP | CLAUSE_TYPE_CLAUSE)
#define CLAUSE_SEMICOLON (30 | CLAUSE_INTONATION_COMMA | CLAUSE_TYPE_CLAUSE)

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static char *g_data_dir = NULL;

/* THE BRIDGE'S OWN CODES, NAMED (2026-12-24). These four are this file's, not eSpeak NG's, and until now
 * nothing outside it said so: a failure was reported as -5 and the next reader had to come here to find out
 * what that meant. They are Kotlin's jint answers, because espeak_ng_STATUS is a 32-bit code whose errno group
 * reads as a small number and whose eSpeak group reads as 0x10000xxx - neither of which a caller should have
 * to know:
 *
 *   -1  ES_COMPILE_NO_BYTES  the byte[] argument could not be read (GetArrayLength/malloc failed). No eSpeak
 *                            call was made at all.
 *   -3  ES_COMPILE_NO_DATA   eSpeak NG was never started for a data directory (espeakInit did not run, or it
 *                            failed). No eSpeak call was made.
 *   -4  ES_COMPILE_NO_VOICE  espeak_ng_SetVoiceByName AND espeak_ng_SetVoiceByProperties both refused the
 *                            voice. The dictionary was never compiled.
 *   -5  ES_COMPILE_REFUSED   the voice WAS selected and espeak_ng_CompileDictionary returned anything other
 *                            than ENS_OK: the compile itself refused. This is the only code that says the
 *                            compiler ran and did not like what it was given, so it is the only one that
 *                            keeps the status it came with (below).
 *
 * espeakVoice answers -1/-3/-4 for the same three conditions; espeakInit answers -1/-2/-3 for its own.
 *
 * WHAT -5 CAN BE, ALL FOUR OF IT (compiledict.c at the pinned commit 724808c5a83f9ef95fdd0db886ba7ba537ff224a;
 * espeak_ng_CompileDictionary has no other non-ENS_OK return):
 *
 *   A. errno from fopen of "<dsource><dict>_rules.txt", then "<dsource><dict>_rules", for READING - the bare
 *      errno: ENOENT 2 if the sources are not where we point, EACCES 13, ENOTDIR 20, EISDIR 21,
 *      ENAMETOOLONG 36, ELOOP 40.
 *   B. errno from fopen of "<path_home>/<dict>_dict" for WRITING - ENOENT 2 if the data directory is not
 *      there, EACCES 13, ENOSPC 28, EROFS 30, EMFILE 24.
 *   C. whatever compile_dictrules returns when the rules text itself is rejected.
 *   D. ENS_COMPILE_ERROR 0x100001ff when ctx->error_count > 0 after the roots, list, listx, emoji and extra
 *      files were compiled: the dictionary's own text was refused, or one of those five could not be read.
 *
 * THE SPLIT THAT MATTERS: A and B are the file system and are our call (the path we pass, the directory we
 * write into); C and D are the data, and the compiler rejecting what it was given. One line to fix or a
 * rework of the install path depends on which of the four this is, which is why the status is kept.
 */
#define ES_COMPILE_NO_BYTES   -1
#define ES_COMPILE_NO_DATA    -3
#define ES_COMPILE_NO_VOICE   -4
#define ES_COMPILE_REFUSED    -5

/* WHAT THE LAST REFUSED COMPILE SAID (2026-12-24). -5 alone says "the compiler refused" and nothing else,
 * which on every API level of the emulator matrix was all we had. eSpeak NG answers a refusal with an
 * espeak_ng_STATUS and, for some of them, an error context naming the file it was processing; both are
 * recorded here and read by espeakCompileStatus/espeakCompileMessage. Written under g_lock with the call
 * that produced them, so a reader cannot see one compile's status beside another's message.
 *
 * THE MESSAGE IS BOUNDED AT 255 BYTES AND SAYS WHEN IT WAS CUT: an error context can hold a path, and a path
 * can be long, and this string ends up in a failure record rather than in a log. */
#define ES_COMPILE_DETAIL_MAX 256
static jint g_compile_status = 0;
static char g_compile_detail[ES_COMPILE_DETAIL_MAX];

/* The status and eSpeak's own sentence for it ("Compile error", "No such file or directory"), with the file
 * its error context named when it named one - espeak_ng_PrintStatusCodeMessage is eSpeak NG's own formatting
 * of exactly those two things, written to a memory stream so nothing goes to a log. The context's contents are
 * not read here: the struct behind it is an internal header (src/libespeak-ng/error.h), and the public API
 * that prints it is the documented route. */
static void record_compile_failure(espeak_ng_STATUS status, espeak_ng_ERROR_CONTEXT context) {
    g_compile_status = (jint) status;
    g_compile_detail[0] = '\0';
    char *text = NULL;
    size_t length = 0;
    FILE *out = open_memstream(&text, &length);
    if (out != NULL) {
        espeak_ng_PrintStatusCodeMessage(status, out, context);
        fclose(out);
    }
    if (text == NULL) {
        /* No memory stream: the sentence without the file name is still worth more than nothing. */
        espeak_ng_GetStatusCodeMessage(status, g_compile_detail, sizeof(g_compile_detail));
        return;
    }
    size_t n = strlen(text);
    while (n > 0 && (text[n - 1] == '\n' || text[n - 1] == '\r' || text[n - 1] == ' ')) text[--n] = '\0';
    if (n >= sizeof(g_compile_detail)) {
        /* A CUT NEVER LANDS INSIDE A NAME (2026-12-24): half a directory or half a file name reads as a
         * different path, and a reader would take the fragment for the real one. So the cut backs off to the
         * last separator in what fits and the truncation is marked at that boundary - ".../dictsource/..."
         * is a path that visibly ends in a truncation, "dictsour" is a path that does not exist. */
        size_t keep = sizeof(g_compile_detail) - 6;
        while (keep > 0 && text[keep] != '/' && text[keep] != '\\') keep--;
        if (keep > 0) {
            memcpy(g_compile_detail, text, keep);
            memcpy(g_compile_detail + keep, "/...", 4);
            g_compile_detail[keep + 4] = '\0';
        } else {
            memcpy(g_compile_detail, text, sizeof(g_compile_detail) - 4);
            memcpy(g_compile_detail + sizeof(g_compile_detail) - 4, "...", 4);
        }
    } else {
        memcpy(g_compile_detail, text, n + 1);
    }
    free(text);
}

/* A Java byte[] as a NUL-terminated C string the caller frees. */
static char *bytes_to_cstr(JNIEnv *env, jbyteArray bytes) {
    if (bytes == NULL) return NULL;
    jsize n = (*env)->GetArrayLength(env, bytes);
    char *out = (char *) malloc((size_t) n + 1);
    if (out == NULL) return NULL;
    if (n > 0) (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *) out);
    if ((*env)->ExceptionCheck(env)) { free(out); return NULL; }
    out[n] = 0;
    return out;
}

/* 0 on success, a negative eSpeak NG error otherwise. */
JNIEXPORT jint JNICALL
Java_com_sachinbaria_easyvoice_PiperNative_espeakInit(JNIEnv *env, jclass cls, jbyteArray dir) {
    (void) cls;
    char *path = bytes_to_cstr(env, dir);
    if (path == NULL) return -1;
    jint result = 0;
    pthread_mutex_lock(&g_lock);
    if (g_data_dir != NULL && strcmp(g_data_dir, path) == 0) {
        free(path);
    } else {
        if (g_data_dir != NULL) { espeak_Terminate(); free(g_data_dir); g_data_dir = NULL; }
        if (espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, path, 0) < 0) {
            free(path);
            result = -2;
        } else {
            g_data_dir = path;
        }
    }
    pthread_mutex_unlock(&g_lock);
    return result;
}

/*
 * Reads eSpeak NG's data directory again, so a language installed on the phone
 * after eSpeak NG started can be spoken without restarting the process
 * (2026-12-22). espeak_SetVoiceByName tries <data>/voices/<name> and
 * <data>/lang/<name> as files first, and only then looks in the voice list --
 * which it builds once and keeps for the life of the process
 * (voices.c: "if (n_voices_list == 0) espeak_ListVoices(NULL)"). Nearly every
 * language lives in a group subdirectory of lang/ (35 groups against three
 * top-level files), so the file lookup cannot see it and that cached list is
 * the only route: without this, the SECOND language installed on a phone in one
 * process is invisible to eSpeak NG, and the dictionary compile inside the
 * install fails before it can write anything.
 *
 * espeak_ListVoices(NULL) is eSpeak NG's own way to do it: it frees the list
 * (FreeVoiceList, which resets the count) and walks <data>/voices and
 * <data>/lang recursively again. 0 on success, -3 when eSpeak NG is not started.
 */
JNIEXPORT jint JNICALL
Java_com_sachinbaria_easyvoice_PiperNative_espeakReload(JNIEnv *env, jclass cls) {
    (void) env;
    (void) cls;
    jint result;
    pthread_mutex_lock(&g_lock);
    result = (g_data_dir == NULL) ? -3 : (espeak_ListVoices(NULL) != NULL ? 0 : -1);
    pthread_mutex_unlock(&g_lock);
    return result;
}

/* 0 when eSpeak NG has the voice (Piper's "espeak": {"voice": ...}). */
JNIEXPORT jint JNICALL
Java_com_sachinbaria_easyvoice_PiperNative_espeakVoice(JNIEnv *env, jclass cls, jbyteArray name) {
    (void) cls;
    char *voice = bytes_to_cstr(env, name);
    if (voice == NULL) return ES_COMPILE_NO_BYTES;
    pthread_mutex_lock(&g_lock);
    jint result = (g_data_dir == NULL) ? ES_COMPILE_NO_DATA : (espeak_SetVoiceByName(voice) == EE_OK ? 0 : ES_COMPILE_NO_VOICE);
    pthread_mutex_unlock(&g_lock);
    free(voice);
    return result;
}

/*
 * Compiles one eSpeak NG dictionary from its sources (2026-12-16, owner: "file
 * size bhi kam ho"): the APK carries the dictionaries' SOURCES, 2.04 MB smaller
 * after xz than the compiled files, and the phone compiles them once, with
 * eSpeak NG's own compiler, into the same files byte for byte (the Kotlin side
 * checks each against the SHA-256 the build wrote; tools/verify/espeakcompile
 * proves it on bionic, 32- and 64-bit). This is what `espeak-ng --compile=<name>`
 * does (eSpeak NG's src/espeak-ng.c, read at the pinned commit): the voice by
 * name -- by language when no voice has that name -- then
 * espeak_ng_CompileDictionary with that voice's own dictionary name, its sources
 * read from `dir` (which ends with the separator) and the result written into
 * the data directory espeakInit named. Its progress lines go to stderr, which is
 * /dev/null in an app. 0 on success, a negative number otherwise.
 */
JNIEXPORT jint JNICALL
Java_com_sachinbaria_easyvoice_PiperNative_espeakCompile(JNIEnv *env, jclass cls, jbyteArray dir, jbyteArray name) {
    (void) cls;
    char *source = bytes_to_cstr(env, dir);
    char *dict = bytes_to_cstr(env, name);
    if (source == NULL || dict == NULL) { free(source); free(dict); return ES_COMPILE_NO_BYTES; }
    jint result;
    pthread_mutex_lock(&g_lock);
    if (g_data_dir == NULL) {
        result = ES_COMPILE_NO_DATA;
    } else {
        espeak_ng_STATUS status = espeak_ng_SetVoiceByName(dict);
        if (status != ENS_OK) {
            espeak_VOICE select;
            memset(&select, 0, sizeof(select));
            select.languages = dict;
            status = espeak_ng_SetVoiceByProperties(&select);
        }
        if (status != ENS_OK) {
            result = ES_COMPILE_NO_VOICE;
        } else {
            espeak_ng_ERROR_CONTEXT context = NULL;
            status = espeak_ng_CompileDictionary(source, NULL, NULL, 0, &context);
            if (status == ENS_OK) {
                g_compile_status = 0;
                g_compile_detail[0] = '\0';
                result = 0;
            } else {
                /* BEFORE THE CONTEXT GOES: it is the only place the refused file's name is, and the status
                 * is the only thing that says which refusal this is. Both are kept, then it is freed. */
                record_compile_failure(status, context);
                result = ES_COMPILE_REFUSED;
            }
            if (context != NULL) espeak_ng_ClearErrorContext(&context);
        }
    }
    pthread_mutex_unlock(&g_lock);
    free(source);
    free(dict);
    return result;
}

/*
 * WHAT THE LAST REFUSED COMPILE SAID, read straight after a non-zero espeakCompile (2026-12-24). The status
 * is eSpeak NG's own espeak_ng_STATUS - 0x100001ff for ENS_COMPILE_ERROR, or a plain errno (2 = no such file,
 * 13 = permission denied, 28 = no space) for the two cases where the compiler could not open a file. The
 * message is eSpeak's sentence for that status, with the file its error context named when it named one,
 * bounded and cut with "..." as record_compile_failure says. Empty when eSpeak filled no context, which is a
 * fact about the refusal rather than a missing value.
 */
JNIEXPORT jint JNICALL
Java_com_sachinbaria_easyvoice_PiperNative_espeakCompileStatus(JNIEnv *env, jclass cls) {
    (void) env;
    (void) cls;
    jint status;
    pthread_mutex_lock(&g_lock);
    status = g_compile_status;
    pthread_mutex_unlock(&g_lock);
    return status;
}

JNIEXPORT jbyteArray JNICALL
Java_com_sachinbaria_easyvoice_PiperNative_espeakCompileMessage(JNIEnv *env, jclass cls) {
    (void) cls;
    char copy[ES_COMPILE_DETAIL_MAX];
    pthread_mutex_lock(&g_lock);
    memcpy(copy, g_compile_detail, sizeof(copy));
    pthread_mutex_unlock(&g_lock);
    size_t len = strlen(copy);
    if (len == 0) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize) len);
    if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, (jsize) len, (const jbyte *) copy);
    return result;
}

/*
 * The phonemes of `text`, clause by clause, as one UTF-8 byte array:
 *     phonemes 0x1F terminator 0x1F ('1' sentence end | '0') 0x1E   ...repeated
 * IPA never contains 0x1E or 0x1F. NULL when eSpeak NG is not initialized.
 */
JNIEXPORT jbyteArray JNICALL
Java_com_sachinbaria_easyvoice_PiperNative_espeakPhonemes(JNIEnv *env, jclass cls, jbyteArray text) {
    (void) cls;
    char *input = bytes_to_cstr(env, text);
    if (input == NULL) return NULL;
    size_t cap = 256, len = 0;
    char *out = (char *) malloc(cap);
    if (out == NULL) { free(input); return NULL; }
    pthread_mutex_lock(&g_lock);
    if (g_data_dir == NULL) {
        pthread_mutex_unlock(&g_lock);
        free(input); free(out);
        return NULL;
    }
    const void *cursor = input;
    while (cursor != NULL) {
        int terminator = 0;
        const char *phonemes = espeak_TextToPhonemesWithTerminator(&cursor, espeakCHARS_AUTO,
                                                                    espeakPHONEMES_IPA, &terminator);
        terminator &= 0x000FFFFF;
        char term = 0;
        if (terminator == CLAUSE_PERIOD) term = '.';
        else if (terminator == CLAUSE_QUESTION) term = '?';
        else if (terminator == CLAUSE_EXCLAMATION) term = '!';
        else if (terminator == CLAUSE_COMMA) term = ',';
        else if (terminator == CLAUSE_COLON) term = ':';
        else if (terminator == CLAUSE_SEMICOLON) term = ';';
        size_t plen = phonemes == NULL ? 0 : strlen(phonemes);
        size_t need = len + plen + 5;
        if (need > cap) {
            while (cap < need) cap *= 2;
            char *grown = (char *) realloc(out, cap);
            if (grown == NULL) { pthread_mutex_unlock(&g_lock); free(input); free(out); return NULL; }
            out = grown;
        }
        if (plen > 0) { memcpy(out + len, phonemes, plen); len += plen; }
        out[len++] = 0x1F;
        if (term != 0) out[len++] = term;
        out[len++] = 0x1F;
        out[len++] = ((terminator & CLAUSE_TYPE_SENTENCE) == CLAUSE_TYPE_SENTENCE) ? '1' : '0';
        out[len++] = 0x1E;
    }
    pthread_mutex_unlock(&g_lock);
    free(input);
    jbyteArray result = (*env)->NewByteArray(env, (jsize) len);
    if (result != NULL && len > 0) (*env)->SetByteArrayRegion(env, result, 0, (jsize) len, (const jbyte *) out);
    free(out);
    return result;
}

/*
 * THE ENTRY POINTS, BOUND ONCE AT LOAD (owner, 2026-12-09: "han Sabhi kar
 * dijiye", item 5 of the binding list; espeakCompile joined them 2026-12-16).
 * The core library has done this since
 * 2026-10-07 (tts_engine_core.cpp, registerNatives): without it ART looks each
 * Java_* symbol up by name the first time it is called. One method per
 * RegisterNatives call, so a signature that ever drifted from PiperNative's
 * costs only that method its binding, and the exported Java_* names stay as the
 * fallback ART uses then. JNI_OnLoad runs inside PiperNative's own class
 * initialisation (its init block loads this library), on that thread, so
 * FindClass finds the class being initialised; a class not found (a harness
 * without it) only leaves the names to resolve as before.
 * tools/verify/registernatives proves it on a real JVM.
 */
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) reserved;
    JNIEnv *env = NULL;
    if (vm == NULL || (*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK || env == NULL) return JNI_VERSION_1_6;
    jclass cls = (*env)->FindClass(env, "com/sachinbaria/easyvoice/PiperNative");
    if (cls == NULL) { (*env)->ExceptionClear(env); return JNI_VERSION_1_6; }
    static const JNINativeMethod methods[] = {
        {"espeakInit", "([B)I", (void *) Java_com_sachinbaria_easyvoice_PiperNative_espeakInit},
        {"espeakVoice", "([B)I", (void *) Java_com_sachinbaria_easyvoice_PiperNative_espeakVoice},
        {"espeakPhonemes", "([B)[B", (void *) Java_com_sachinbaria_easyvoice_PiperNative_espeakPhonemes},
        {"espeakCompile", "([B[B)I", (void *) Java_com_sachinbaria_easyvoice_PiperNative_espeakCompile},
        {"espeakCompileStatus", "()I", (void *) Java_com_sachinbaria_easyvoice_PiperNative_espeakCompileStatus},
        {"espeakCompileMessage", "()[B", (void *) Java_com_sachinbaria_easyvoice_PiperNative_espeakCompileMessage},
        {"espeakReload", "()I", (void *) Java_com_sachinbaria_easyvoice_PiperNative_espeakReload},
    };
    for (size_t i = 0; i < sizeof(methods) / sizeof(methods[0]); i++) {
        if ((*env)->RegisterNatives(env, cls, &methods[i], 1) != JNI_OK) (*env)->ExceptionClear(env);
    }
    (*env)->DeleteLocalRef(env, cls);
    return JNI_VERSION_1_6;
}
