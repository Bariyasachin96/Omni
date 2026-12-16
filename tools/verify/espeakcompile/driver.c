/*
 * The app's own compile of the eSpeak NG dictionaries, outside Android: the
 * REAL piper_bridge.c, linked in, called through a JNIEnv of our own that has
 * exactly what the bridge's two calls use (GetArrayLength, GetByteArrayRegion,
 * ExceptionCheck) -- espeakInit once, then espeakCompile for every dictionary of
 * the manifest, in its order, in ONE process, as PiperEngine.unpackEspeak calls
 * them.
 *   driver <data-parent> <source-dir/> <manifest>
 * Exits non-zero at the first failure.
 */
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

jint Java_com_sachinbaria_easyvoice_PiperNative_espeakInit(JNIEnv *env, jclass cls, jbyteArray dir);
jint Java_com_sachinbaria_easyvoice_PiperNative_espeakCompile(JNIEnv *env, jclass cls, jbyteArray dir, jbyteArray name);

struct bytes { jsize n; const char *p; };
static jsize JNICALL length_of(JNIEnv *env, jarray a) { (void) env; return ((struct bytes *) a)->n; }
static void JNICALL region_of(JNIEnv *env, jbyteArray a, jsize start, jsize len, jbyte *buf) {
    (void) env;
    memcpy(buf, ((struct bytes *) a)->p + start, (size_t) len);
}
static jboolean JNICALL no_exception(JNIEnv *env) { (void) env; return JNI_FALSE; }
static jbyteArray bytes_of(struct bytes *b, const char *s) { b->n = (jsize) strlen(s); b->p = s; return (jbyteArray) b; }

int main(int argc, char **argv) {
    if (argc != 4) { fprintf(stderr, "driver <data-parent> <source-dir/> <manifest>\n"); return 2; }
    /* The function table, by the type JNIEnv points to: the NDK's jni.h names
     * the struct JNINativeInterface, the JDK's JNINativeInterface_. */
    __typeof__(*(JNIEnv) 0) fns = {
        .GetArrayLength = length_of,
        .GetByteArrayRegion = region_of,
        .ExceptionCheck = no_exception,
    };
    JNIEnv table = &fns;
    JNIEnv *env = &table;
    struct bytes a, b;
    int r = Java_com_sachinbaria_easyvoice_PiperNative_espeakInit(env, NULL, bytes_of(&a, argv[1]));
    if (r != 0) { fprintf(stderr, "espeakInit = %d\n", r); return 3; }
    FILE *m = fopen(argv[3], "r");
    if (m == NULL) { fprintf(stderr, "no manifest\n"); return 4; }
    char line[8192], name[64];
    int n = 0;
    struct timespec t0, t1;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    while (fgets(line, sizeof(line), m) != NULL) {
        if (sscanf(line, "%63s", name) != 1) continue;
        r = Java_com_sachinbaria_easyvoice_PiperNative_espeakCompile(env, NULL, bytes_of(&a, argv[2]), bytes_of(&b, name));
        if (r != 0) { fprintf(stderr, "espeakCompile %s = %d\n", name, r); return 5; }
        n++;
    }
    clock_gettime(CLOCK_MONOTONIC, &t1);
    fclose(m);
    printf("compiled %d dictionaries in %.2f s\n", n, (double) (t1.tv_sec - t0.tv_sec) + (double) (t1.tv_nsec - t0.tv_nsec) / 1e9);
    return 0;
}
