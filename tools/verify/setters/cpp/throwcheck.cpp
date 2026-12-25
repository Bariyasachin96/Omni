// THE FAKE JNI'S THROW SLOT, PROVEN BEFORE ANY SETTER USES IT (2026-12-25).
//
// fakejni.h had no ThrowNew and ExceptionCheck always answered JNI_FALSE, so a
// JNI function that REFUSES a call -- setReadingSettings throws
// IllegalArgumentException when it is not given 7 codes and 10 values -- could
// only abort the harness. This checks the slot directly, without the core: a
// throw is recorded with its class and message, ExceptionCheck reports it,
// ExceptionClear resets it, and a second throw after a clear is recorded again.
#include <cstdio>
#include <string>
#include "fakejni.h"

static int bad = 0;
static void want(const char* what, const std::string& got, const std::string& expected) {
    if (got == expected) return;
    bad++;
    printf("FAIL  %s: want [%s], got [%s]\n", what, expected.c_str(), got.c_str());
}

int main() {
    JNIEnv* env = fakejni::env();

    want("nothing thrown yet", fakejni::thrownClass, "");
    if (env->ExceptionCheck()) { bad++; printf("FAIL  ExceptionCheck true before any throw\n"); }

    jclass c = env->FindClass("java/lang/IllegalArgumentException");
    env->ThrowNew(c, "setReadingSettings takes 7 codes and 10 values");
    want("the class is the one FindClass named", fakejni::thrownClass, "java/lang/IllegalArgumentException");
    want("the message", fakejni::thrownMessage, "setReadingSettings takes 7 codes and 10 values");
    if (!env->ExceptionCheck()) { bad++; printf("FAIL  ExceptionCheck false after a throw\n"); }

    env->ExceptionClear();
    want("cleared", fakejni::thrownClass, "");
    if (env->ExceptionCheck()) { bad++; printf("FAIL  ExceptionCheck true after a clear\n"); }

    // A SECOND THROW AFTER A CLEAR, because the harness calls four setters in a
    // row and one refusal must not hide the next.
    jclass c2 = env->FindClass("java/lang/IllegalStateException");
    env->ThrowNew(c2, "second");
    want("the second throw's class", fakejni::thrownClass, "java/lang/IllegalStateException");
    want("the second throw's message", fakejni::thrownMessage, "second");

    if (bad != 0) { printf("FAIL  throwcheck           %d assertion(s)\n", bad); return 1; }
    printf("ok    throwcheck           class, message, ExceptionCheck, clear, and a second throw\n");
    printf("HARNESS VERDICT: PASS throwcheck assertions=5 fails=0\n");
    return 0;
}
