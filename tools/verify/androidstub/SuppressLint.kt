package android.annotation

// A STUB FOR THE JVM HARNESSES (2026-12-25). Cld2Bridge.kt carries
// @SuppressLint("UnsafeDynamicallyLoadedCode") -- a lint suppression, not
// behaviour -- and the port's Kotlin is compiled off-device by portreplay and
// selfcheck, where no Android SDK exists. Without this the two harnesses that
// gate the port fail to COMPILE on the branch, which is how this was found: the
// portreplay window could not run at all on landing/fixedSlots 795aaa7.
//
// It is a stub on purpose: the annotation is read by lint on a device build and
// by nothing at runtime, so a class with the same name and one value is the
// whole of what the harness needs.
@Retention(AnnotationRetention.SOURCE)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.EXPRESSION, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.LOCAL_VARIABLE, AnnotationTarget.CONSTRUCTOR, AnnotationTarget.TYPE)
annotation class SuppressLint(val value: String)
