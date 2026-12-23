package com.sachinbaria.easyvoice

// THE SCRIPT OF ONE CHARACTER, for the span walk.
//
// libcld2's getLanguageSpans classifies each character into a script slot and
// then groups runs of the same slot. This is that classification, and it is the
// first piece of the span walk to come across.
//
// A letter below U+0080 is Latin - the folded byte is in A-Z - and anything else
// below U+0080 carries no script information, which is why a digit or a space
// never starts a run. Above ASCII the slot comes from the generated table
// (UnicodeData.spanSlot): a character takes its Script's slot, and a
// Common/Inherited one the single slot its Script_Extensions names, or none. That
// is why the danda stays neutral - a dozen scripts write it, so it names none.
internal object Spans {

    fun scriptSlot(cp: Int): Int {
        if (cp < 0x80) {
            val folded = cp and 0x5F
            return if (folded in 0x41..0x5A) 1 else -1
        }
        return UnicodeData.valueOf(UnicodeData.spanSlot, cp, -1)
    }

}
