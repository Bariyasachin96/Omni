package com.sachinbaria.easyvoice

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// A LANGUAGE INSTALLED AFTER eSPEAK NG HAS STARTED MUST BE SPEAKABLE WITHOUT A
// RESTART (2026-12-22). eSpeak NG reads its language files when it needs a voice
// list and then keeps that list for the life of the process: espeak_SetVoiceByName
// first tries <data>/voices/<name> and <data>/lang/<name> as FILES, and only when
// that misses does it scan lang/ recursively -- once, because the list it builds
// is cached (voices.c: "if (n_voices_list == 0) espeak_ListVoices(NULL)").
//
// Nearly every language lives in a group subdirectory of lang/ (35 groups against
// three top-level files: eu, ko, qu), so the file lookup cannot see them and the
// cached list is the only route. This app installs a language's data on demand, on
// a phone that has already started eSpeak NG: the first language is in the list
// because the list is built while its own files are on the phone, and a language
// installed afterwards is not -- until the process restarts.
//
// This is the product's own path, not a model of it: PiperEngine.awaitLanguage is
// what a voice download calls, and PiperNative.espeakVoice is what the synthesis
// path calls before it speaks.
@RunWith(AndroidJUnit4::class)
class EspeakLanguageReloadTest {

    @Test
    fun aLanguageInstalledAfterEspeakStartsIsSpeakable() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx: Context = instrumentation.targetContext.applicationContext

        // 1. The first language. This is the download path: it unpacks the shared
        //    tables if they are not there, starts eSpeak NG, fetches this language's
        //    file and dictionary sources, compiles the dictionary and checks it.
        assertTrue(
            "the first language (en) could not be set up -- this is a download or " +
                "compile failure, not the reload bug",
            runBlocking { PiperEngine.awaitLanguage(ctx, "en") })
        assertEquals(
            "eSpeak NG does not know the first language (en), which it was started with",
            0, PiperNative.espeakVoice("en".toByteArray(Charsets.UTF_8)))

        // 2. A second language, installed in the SAME process, after eSpeak NG has
        //    already started and built its voice list.
        assertTrue(
            "the second language (hi) could not be set up after eSpeak NG had started " +
                "-- this is the reload bug: the dictionary compile inside the install " +
                "cannot select the language because eSpeak NG's voice list is stale",
            runBlocking { PiperEngine.awaitLanguage(ctx, "hi") })
        assertEquals(
            "eSpeak NG does not know the language (hi) that was installed after it " +
                "started: the voice list it keeps was built before the file was on the phone",
            0, PiperNative.espeakVoice("hi".toByteArray(Charsets.UTF_8)))
    }
}
