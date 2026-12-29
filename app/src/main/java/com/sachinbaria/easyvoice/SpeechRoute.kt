package com.sachinbaria.easyvoice

import android.media.AudioAttributes

// THE ONE PLACE THE SPEECH ROUTE IS DEFINED (2026-12-30). Two copies of this pair existed - one in the service, one in
// AppSpeech for the Test sentence and the voice sample - agreeing only because nobody had changed either. The switch
// now decides which pair is applied, so a second copy is not a tidiness problem: it is a way for the Test sentence to
// be routed differently from the reader's own speech with nobody hearing it as a bug. Every user of the pair reads it
// here, and invariants.sh fails if either constant is named in a second file.
//   NOTHING OF OURS IS A NUMBER: USAGE_ASSISTANCE_ACCESSIBILITY, USAGE_MEDIA and CONTENT_TYPE_SPEECH are the platform's
// own constants, and the media pair is named explicitly rather than left to whatever an engine happens to default to.
object SpeechRoute {
    // The reader's route: the accessibility audio stream, the same pair AOSP builds for a request whose client sent none.
    val accessibility: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
    // The other route, for the one switch that asks for it (some OEM phones do not let a second app take the
    // accessibility stream at all, and silence is the alternative).
    val media: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
    fun forStrip(stripOn: Boolean): AudioAttributes = if (stripOn) media else accessibility
}
