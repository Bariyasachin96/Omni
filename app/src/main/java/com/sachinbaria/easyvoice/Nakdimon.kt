package com.sachinbaria.easyvoice

import android.content.Context
import java.io.File

// ==========================================================================
//  NAKDIMON: THE HEBREW VOICE'S OTHER HALF (2026-12-26).
//
//  he_IL-saspeech-medium was trained on Piper's Hebrew frontend and on nothing
//  else: Nakdimon restores the niqqud Hebrew is written without, and HebrewRules
//  turns the pointed text into IPA. The rules are Kotlin in this tree
//  (HebrewRules.kt); the model is not, and it is 21.3 MB, so it is downloaded
//  on demand with the voice - never in the APK - and checked against the size
//  and hash pinned here before it is used.
//
//  WHERE IT COMES FROM. Piper's own repository ships the ONNX export beside the
//  frontend that uses it (src/piper_tts/hebrew/nakdimon.onnx, MIT, from
//  github.com/elazarg/nakdimon - the SOURCE and LICENSE files sit in the same
//  folder). The address below is pinned to the commit the bytes were taken from,
//  not to a branch: a raw file behind `main` can change without a version
//  number, and a model that changes under a hash is a voice that stops speaking
//  or speaks something else. The size and sha256 are what PiperVoices checks a
//  download against, the same way it checks a voice's own two files.
//
//  ONE FILE, ONE NAME. It lives beside the voices, not inside one, because it is
//  a frontend and not a voice: any Hebrew voice this catalogue ever grows would
//  share it. The file IS the marker (it is renamed into place only after its
//  hash checks), so an interrupted download leaves nakdimon.onnx.part and never
//  a file that looks installed.
// ==========================================================================
object Nakdimon {
    // The model, as Piper's repository publishes it at this commit.
    const val COMMIT = "245850d8bf196dea4934b90536d58bbb3b48a216"
    const val URL = "https://raw.githubusercontent.com/OHF-Voice/piper1-gpl/" + COMMIT +
        "/src/piper_tts/hebrew/nakdimon.onnx"
    const val SIZE = 21_312_753L
    const val SHA256 = "9ff491dcc7d66392019d427a98b97d5de10c0d721628ae740858174ae22b190e"

    // Where it lives on the phone: beside the voices, under the same root.
    @JvmStatic fun dir(ctx: Context): File = File(ctx.filesDir, "piper/nakdimon")

    @JvmStatic fun file(ctx: Context): File = File(dir(ctx), "nakdimon.onnx")

    // Whether the model is here: the published size, which is what a truncated
    // download fails. The hash was checked when it was written, and the file is
    // renamed into place only after that check.
    @JvmStatic fun installed(ctx: Context): Boolean = file(ctx).let { it.isFile && it.length() == SIZE }
}
