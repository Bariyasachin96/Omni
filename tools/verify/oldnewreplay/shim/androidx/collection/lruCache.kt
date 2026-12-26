package androidx.collection

// androidx.collection.LruCache, as much of it as IsoCodes.kt uses, on a JVM.
//
// IsoCodes keeps three caches with it. The class is AndroidX, so a JVM build has no version of it
// at all; this is the same contract - a bounded map that computes a missing value with `create`,
// stores it, and evicts the least recently used entry when it is over size - written small enough
// to read. The harness compiles this instead of the library, which changes nothing the port can
// observe: what IsoCodes gets is a cache, and the value it gets back for a key is the value
// `create` gave for that key.
class lruCache<K : Any, V : Any>(private val maxSize: Int, private val create: ((K) -> V)? = null) {
    private val map = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxSize
    }
    operator fun get(key: K): V? {
        map[key]?.let { return it }
        val made = create?.invoke(key) ?: return null
        map[key] = made
        return made
    }
    fun put(key: K, value: V): V? = map.put(key, value)
    fun size(): Int = map.size
}
