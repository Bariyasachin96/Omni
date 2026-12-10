// Stand-in for android.content.Context: the one AudioManager it hands out is
// the app's (one per process, as ContextImpl's CachedServiceFetcher does).
package android.content
open class Context {
    open val applicationContext: Context get() = this
    open fun <T> systemService(c: Class<T>): T? = null
}
