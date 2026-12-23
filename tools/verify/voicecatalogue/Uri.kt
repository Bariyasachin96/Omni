package android.net

// Android's Uri.encode, as much of it as the lifted catalogue code uses: the
// harness runs on the JVM and PiperVoices.Voice.url encodes each segment of a
// file's path before joining them. The characters Android leaves alone are the
// unreserved ones; URLEncoder's form encoding differs only in the space, which
// a voice's key never has.
object Uri {
    @JvmStatic
    fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
