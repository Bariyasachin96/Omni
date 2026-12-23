package androidx.core.net

// androidx.core's KTX extension, in one line: it calls Uri.parse and returns what it returns. The app calls it
// because that is the documented conversion for a String (and what lint asks for with warningsAsErrors); here
// it delegates to the same stand-in Uri.kt provides, so the lifted code compiles against one fake, not two.
fun String.toUri(): android.net.Uri = android.net.Uri.parse(this)
