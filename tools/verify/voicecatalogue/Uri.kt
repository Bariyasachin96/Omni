package android.net

// A STAND-IN FOR THE PLATFORM'S Uri, AND IT SAYS SO (2026-12-23).
//
// This harness runs on the JVM, where android.net.Uri does not exist, so the lifted catalogue code needs
// something to compile against. It is a fake, not the platform: what it can prove is that the app calls the
// builder in the right order with the right segments, not that Android's own encoding is right - that is
// Android's, and the addresses themselves are checked against the hub by check.py beside this file.
//
// It grew on 2026-12-23 because b8ee4957 moved PiperVoices.Voice.url onto Uri.Builder: the app no longer
// encodes and joins a path itself, so the harness needs the platform's parse/appendPath/build to compile it.
// The encoding is the approximation it always was - java.net.URLEncoder leaves the same characters alone for
// a voice's key (letters, digits, "-", "_", "."), and its form encoding differs from Android's only in the
// space, which a key never has.
class Uri private constructor(private val text: String) {
    fun buildUpon(): Builder = Builder(text)
    override fun toString(): String = text

    class Builder(base: String) {
        private val sb = StringBuilder(base)
        fun appendPath(segment: String): Builder {
            // Android's Builder.appendPath: a separator before the segment unless the path already ends in
            // one, then the segment encoded as a whole.
            if (sb.isNotEmpty() && sb[sb.length - 1] != '/') sb.append('/')
            sb.append(encode(segment))
            return this
        }
        fun build(): Uri = Uri(sb.toString())
    }

    companion object {
        @JvmStatic
        fun parse(s: String): Uri = Uri(s)

        @JvmStatic
        fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}
