// android.os, as much of it as the lifted logger uses (2026-12-24, CI health): the tracing layer's header writes
// the pid with android.os.Process.myPid(), and the lifted copy has no android.os at all, so the harness stopped
// compiling the moment that line landed (run 51535261066, "unresolved reference 'os'").
//
// A fixed number, not the real pid: this harness compares two builds of the same logger, and a pid that changed
// between the arms would show up as a difference in the log text that has nothing to do with the logger.
package android.os

object Process {
    fun myPid(): Int = 4242
}
