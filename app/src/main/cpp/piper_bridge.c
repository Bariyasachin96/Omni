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
#include <stdlib.h>
#include <string.h>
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

/* 0 when eSpeak NG has the voice (Piper's "espeak": {"voice": ...}). */
JNIEXPORT jint JNICALL
Java_com_sachinbaria_easyvoice_PiperNative_espeakVoice(JNIEnv *env, jclass cls, jbyteArray name) {
    (void) cls;
    char *voice = bytes_to_cstr(env, name);
    if (voice == NULL) return -1;
    pthread_mutex_lock(&g_lock);
    jint result = (g_data_dir == NULL) ? -3 : (espeak_SetVoiceByName(voice) == EE_OK ? 0 : -4);
    pthread_mutex_unlock(&g_lock);
    free(voice);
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
 * THE THREE ENTRY POINTS, BOUND ONCE AT LOAD (owner, 2026-12-09: "han Sabhi kar
 * dijiye", item 5 of the binding list). The core library has done this since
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
    };
    for (size_t i = 0; i < sizeof(methods) / sizeof(methods[0]); i++) {
        if ((*env)->RegisterNatives(env, cls, &methods[i], 1) != JNI_OK) (*env)->ExceptionClear(env);
    }
    (*env)->DeleteLocalRef(env, cls);
    return JNI_VERSION_1_6;
}
