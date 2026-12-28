package com.sachinbaria.easyvoice

import android.content.Context
import androidx.startup.Initializer
import java.io.File

// THE LIBRARY'S PAGES, ASKED FOR AT PROCESS START (2026-12-28).
//
// This is the platform half of what nativeRewarmTables did. The core's warm ran madvise(MADV_WILLNEED) over
// the library's read-only segments so CLD2's tables were in the page cache before anyone waited for them, and
// then madvise(MADV_POPULATE_READ) to fill the page tables as well. The page cache is per inode, so a plain
// read of the library file populates exactly the pages the mapping will use: that is the first half, done with
// an API that has existed since API 1. The second half has no public API on the phones this app installs on -
// android.system.Os.posix_fadvise is marked "API under development" and Os.madvise is SDK extension 37.1 - so
// it is not replaced here, and whether the minor faults it saved are audible is measured, not argued.
//
// The native warm stays in place until that measurement exists: this file adds a read, it removes nothing.
internal class LibWarmup : Initializer<Unit> {
    override fun create(context: Context) {
        val library = File(context.applicationInfo.nativeLibraryDir, LIBRARY)
        if (!library.isFile) return
        val worker = Thread({
            try {
                val buffer = ByteArray(256 * 1024)
                library.inputStream().use { input -> while (input.read(buffer) >= 0) { } }
            } catch (_: Throwable) {
                // A warm that fails costs the first detection the faults it always had. Nothing is reported:
                // the user asked for none of this, and a line here would be noise in every run.
            }
        }, "easyvoice-warm")
        worker.isDaemon = true
        worker.priority = Thread.MIN_PRIORITY
        worker.start()
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()

    private companion object {
        // The library the core is built into: the same name System.loadLibrary uses in the service.
        const val LIBRARY = "libeasyvoice.so"
    }
}
