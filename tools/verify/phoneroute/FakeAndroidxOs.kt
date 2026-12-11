// androidx.core.os.ExecutorCompat: core's HandlerExecutor posts to the Handler and
// throws RejectedExecutionException when the post is refused (a quit looper).
package androidx.core.os
object ExecutorCompat {
    @JvmStatic fun create(handler: android.os.Handler): java.util.concurrent.Executor =
        java.util.concurrent.Executor {
            if (!handler.post(it)) throw java.util.concurrent.RejectedExecutionException("$handler is shutting down")
        }
}
