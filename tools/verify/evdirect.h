// STILL HERE FOR ONE RECORDER THAT CANNOT RUN (2026-12-28). Its users were autottslog's recorder, which is
// deleted, and latency's record.cpp, which is kept but exits at its own guard because the core it recorded
// from is gone. The header stays because latency's recorder still includes it, and a header two files
// included is not deleted to make a tidy-up: when that recorder goes, this goes with it.
//
// processDirect AS IT WAS CALLED BEFORE 2026-11-20 -- the reading settings with
// every call -- for the harnesses that drive the native core's real JNI entry
// points. The core now takes them through setReadingSettings and keeps them
// until they change (the service: EasyVoiceTtsService.tellCoreReading), and
// processDirect takes the text alone. evDirect makes both calls, so a
// harness's cases read as before; it hands the settings over every time, which
// only costs time (latency/ times the two apart).
#pragma once
#include <jni.h>

extern "C" {
JNIEXPORT void JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setReadingSettings(JNIEnv*, jclass, jobjectArray, jintArray);
JNIEXPORT jobjectArray JNICALL Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_processDirect(JNIEnv*, jclass, jstring);
}

static void evReading(JNIEnv* env, jstring lat, jstring nonLat, jstring mode,
                      jint numberMode, jstring numberSpecific, jint punctuationMode, jstring punctuationSpecific,
                      jint emojiMode, jstring emojiSpecific, jboolean punctuationInFlow, jboolean smartNumber,
                      jint smartNumberGroupSize, jstring neutralDefault, jint neutralType,
                      jboolean disableAdvancedDetection, jboolean detect, jboolean singleStops) {
    jclass stringClass = env->FindClass("java/lang/String");
    jobjectArray codes = env->NewObjectArray(7, stringClass, nullptr);
    jstring parts[7] = {lat, nonLat, mode, numberSpecific, punctuationSpecific, emojiSpecific, neutralDefault};
    for (jsize i = 0; i < 7; i++) env->SetObjectArrayElement(codes, i, parts[i]);
    jint v[10] = {numberMode, punctuationMode, emojiMode, punctuationInFlow ? 1 : 0, smartNumber ? 1 : 0,
                  smartNumberGroupSize, neutralType, disableAdvancedDetection ? 1 : 0, detect ? 1 : 0, singleStops ? 1 : 0};
    jintArray values = env->NewIntArray(10);
    env->SetIntArrayRegion(values, 0, 10, v);
    Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_setReadingSettings(env, nullptr, codes, values);
    env->DeleteLocalRef(values);
    env->DeleteLocalRef(codes);
}

static jobjectArray evDirect(JNIEnv* env, jclass, jstring text, jstring lat, jstring nonLat, jstring mode,
                             jint numberMode, jstring numberSpecific, jint punctuationMode, jstring punctuationSpecific,
                             jint emojiMode, jstring emojiSpecific, jboolean punctuationInFlow, jboolean smartNumber,
                             jint smartNumberGroupSize, jstring neutralDefault, jint neutralType,
                             jboolean disableAdvancedDetection, jboolean detect, jboolean singleStops) {
    evReading(env, lat, nonLat, mode, numberMode, numberSpecific, punctuationMode, punctuationSpecific, emojiMode,
              emojiSpecific, punctuationInFlow, smartNumber, smartNumberGroupSize, neutralDefault, neutralType,
              disableAdvancedDetection, detect, singleStops);
    return Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_processDirect(env, nullptr, text);
}
