import com.sachinbaria.easyvoice.Cld2Bridge
fun main() {
    val cases = listOf("नमस्ते दुनिया", "hello world this is English text", "مرحبا بالعالم")
    for (t in cases) {
        val s = Cld2Bridge.summary(t.toByteArray(Charsets.UTF_8), Cld2Bridge.UNKNOWN_LANGUAGE)
        println("$t -> " + (s?.let { Cld2Bridge.code(it.summary) + " reliable=" + it.reliable + " top3=" + it.lang3.joinToString(",") { l -> Cld2Bridge.code(l) } } ?: "null"))
    }
}
