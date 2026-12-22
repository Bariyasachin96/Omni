package com.sachinbaria.easyvoice

import org.junit.Assert.assertEquals
import org.junit.Test

// THE IN-APP ENGINE'S NAME IS STORED IN USERS' SETTINGS, so it is pinned here.
//
// Every language set up on a Piper voice carries this string as its engine, in
// the language list, in the voice rows and in the stored preferences. It is
// derived from the application id rather than typed out (J-13 in docs/jugaad.md),
// so an applicationId change would otherwise rename every Piper row silently and
// leave those languages pointing at an engine nothing writes. This test is what
// turns that into a red build instead. The literal is the value shipped since
// 2026-11-25 and must not move.
class PiperVoicesTest {
    @Test
    fun theInAppEngineNameIsTheOneUsersHaveStored() {
        assertEquals("com.sachinbaria.easyvoice.piper", PiperVoices.ENGINE)
    }

    @Test
    fun theInAppEngineNameIsDerivedFromTheApplicationId() {
        assertEquals(BuildConfig.APPLICATION_ID + ".piper", PiperVoices.ENGINE)
    }
}
