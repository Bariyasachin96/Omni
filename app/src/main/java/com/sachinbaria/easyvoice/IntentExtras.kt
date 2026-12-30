package com.sachinbaria.easyvoice

// THE INTENT EXTRA NAMES, WRITTEN ONCE (2026-12-25). "app_pkg" and "lang_index" were string
// literals at eight sites in five files: written by one screen and read by another. A typo on
// either side is SILENT -- the reader gets no package (and shows an empty screen) or index -1
// (and opens on nothing) with no error anywhere -- which is why these are consts rather than
// tidiness. One const per extra, spelled as the literals were, so nothing on the wire changes.
object IntentExtras {
    // The package an app voice screen is about.
    const val APP_PKG = "app_pkg"
    // The index of the language a setup screen was opened for (-1 when absent).
    const val LANG_INDEX = "lang_index"
}
