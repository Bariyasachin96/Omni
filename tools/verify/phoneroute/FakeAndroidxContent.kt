// androidx.core.content.getSystemService, reified: ContextCompat.getSystemService.
package androidx.core.content
inline fun <reified T : Any> android.content.Context.getSystemService(): T? = this.systemService(T::class.java)
