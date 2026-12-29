// Hand-written driver: the four outcomes a scan step can have, old code against
// new. Every number asserted here is a property the fix has to hold, and the old
// code is run for the same input so the harness can say the defect is real.
var fails = 0

fun check(what: String, ok: Boolean) {
    println((if (ok) "  ok   " else "  FAIL ") + what)
    if (!ok) fails++
}

fun run(name: String, o: World, n: World) {
    println(name)
    println("  old: read=" + (o.myIndex in o.succeeded) + " binds=" + o.binds + " reads=" + o.model.reads +
            " waited=" + o.waitedMs() + " ms")
    println("  new: read=" + (n.myIndex in n.succeeded) + " binds=" + n.binds + " reads=" + n.model.reads +
            " waited=" + n.waitedMs() + " ms")
}

fun main() {
    // 1. THE RACE (the owner's report): onInit SUCCESS, the voice list not loaded
    // yet, so every fresh bind's first read is empty. Re-binding loses it again.
    val o1 = OldRead(EngineModel(1)).run(); val n1 = NewRead(EngineModel(1)).run()
    run("SUCCESS with an empty list once per bind, then voices", o1, n1)
    check("old code leaves the engine unread (the defect this fixes)", o1.unread())
    // REWRITTEN 2026-12-24 (owner via main: "once"). The eight asks at 250 ms are gone: an engine that answers
    // with an empty list is asked ONCE and left unanswered for this scan, because a cold engine needs longer than
    // two seconds and counting to eight is the clock he ruled out. What carries this assertion now: the scan does
    // not spend a second bind on it, does not wait at all, and the utterance that needs the engine asks next.
    check("new code asks once and leaves a cold engine unanswered", n1.unread())
    check("new code reads it on the client it already had, without re-binding", n1.binds == 1)
    check("new code waits not at all", n1.waitedMs() == 0L)

    // 2. AN ENGINE THAT NEVER FILLS: bounded, and still failed for this scan only.
    val o2 = OldRead(EngineModel(999)).run(); val n2 = NewRead(EngineModel(999)).run()
    run("SUCCESS with an empty list for ever", o2, n2)
    check("both leave it unread", o2.unread() && n2.unread())
    check("new code does not re-bind", n2.binds == 1)
    // REWRITTEN 2026-12-24: there is no eight-wait bound to assert any more - one ask, no wait, no clock.
    check("new code asks once", n2.model.reads == 1)
    check("new code spends no wait at all", n2.waitedMs() == 0L)
    check("old code spends a second bind on it", o2.binds == 2)

    // 3. THE ORDINARY CASE: voices on the first read.
    val o3 = OldRead(EngineModel(0)).run(); val n3 = NewRead(EngineModel(0)).run()
    run("voices on the first read", o3, n3)
    check("both read it, one bind, one read", !o3.unread() && !n3.unread() && n3.binds == 1 && n3.model.reads == 1)
    check("new code does not wait at all", n3.waitedMs() == 0L)

    // 4. A READ THAT CAME BACK NULL keeps the retry (2026-09-23), unchanged.
    val o4 = OldRead(EngineModel(0, "null")).run(); val n4 = NewRead(EngineModel(0, "null")).run()
    run("getVoices null every time", o4, n4)
    check("both retry once with a fresh bind, as before", o4.binds == 2 && n4.binds == 2)
    check("both leave it unread after the retry", o4.unread() && n4.unread())
    check("new code does not wait on a null answer", n4.waitedMs() == 0L)

    // 5. VOICES LISTED, NONE USABLE: not the empty-list race, keeps the retry.
    val o5 = OldRead(EngineModel(0, "unusable")).run(); val n5 = NewRead(EngineModel(0, "unusable")).run()
    run("a list whose voices are all unusable", o5, n5)
    check("both retry once with a fresh bind, as before", o5.binds == 2 && n5.binds == 2)
    check("new code does not wait on an unusable list", n5.waitedMs() == 0L)

    // 6. THE WEDGED ENGINE (2026-12-29): the case a withTimeoutOrNull replacement has to reproduce, written before
    // the replacement exists so the silence path has a proof rather than an argument. The latch is the app's own
    // takeOver(), and the timeout body is the app's own Runnable, both lifted by gen.py.
    println("an engine that never answers")
    val o6 = OldRead(EngineModel(0)).also { it.arm(); it.fireTimeout() }
    val n6 = NewRead(EngineModel(0)).also { it.arm(); it.fireTimeout() }
    println("  old: failed=" + (o6.myIndex in o6.failed) + " advanced=" + o6.advanced + " client=" + (o6.cell[0] != null))
    println("  new: failed=" + (n6.myIndex in n6.failed) + " advanced=" + n6.advanced + " client=" + (n6.cell[0] != null))
    check("the timeout fails the engine for this scan", n6.myIndex in n6.failed)
    check("the timeout moves the scan on, once", n6.advanced == 1)
    check("the timeout releases the client it gave up on", n6.cell[0] == null)
    check("the wedged engine is not counted as read", n6.unread())

    // 7. THE ANSWER WINS THE RACE: it arrives, and the timeout that was already armed must do nothing.
    println("the answer arrives, then the timeout is late")
    val o7 = OldRead(EngineModel(0)).also { it.arm(); it.startEngine("(first)"); it.fireTimeout() }
    val n7 = NewRead(EngineModel(0)).also { it.arm(); it.startEngine("(first)"); it.fireTimeout() }
    println("  old: read=" + (o7.myIndex in o7.succeeded) + " failed=" + (o7.myIndex in o7.failed) + " advanced=" + o7.advanced)
    println("  new: read=" + (n7.myIndex in n7.succeeded) + " failed=" + (n7.myIndex in n7.failed) + " advanced=" + n7.advanced)
    check("the answer is the one that counts", n7.myIndex in n7.succeeded)
    check("the late timeout does not fail the engine", n7.myIndex !in n7.failed)
    // The answer itself moves the scan on once - that is the ordinary path, and case 3 is the same number. What
    // this asserts is that the late timeout does not add a second step on top of it.
    check("the late timeout does not move the scan on a second time", n7.advanced == n3.advanced)

    // 8. THE TIMEOUT WINS THE RACE: it fires first, and the answer that lands afterwards must be ignored.
    println("the timeout fires, then the answer arrives late")
    // The late answer is an EMPTY list on purpose: that is the shape that reaches applyRead's own takeOver() call
    // (the cold-engine branch), so the latch itself is exercised and not only the guard above it.
    val o8 = OldRead(EngineModel(0)).also { it.arm(); it.fireTimeout(); it.read(emptySet()) }
    val n8 = NewRead(EngineModel(0)).also { it.arm(); it.fireTimeout(); it.read(emptySet()) }
    println("  old: read=" + (o8.myIndex in o8.succeeded) + " failed=" + (o8.myIndex in o8.failed) + " advanced=" + o8.advanced)
    println("  new: read=" + (n8.myIndex in n8.succeeded) + " failed=" + (n8.myIndex in n8.failed) + " advanced=" + n8.advanced)
    check("the late answer does not count as a read", n8.unread())
    check("the late answer does not un-fail the engine", n8.myIndex in n8.failed)
    check("the late answer does not move the scan on a second time", n8.advanced == 1)

    // 9. THE LATCH ITSELF, TAKEN EXACTLY ONCE. Cases 6-8 show the outcomes on a single thread, where applyRead's
    // own `if (handled) return` is the guard that fires first; this one asks the latch the question directly, which
    // is the only way a single-threaded harness can see the guard that matters on the phone, where the answer lands
    // on a callback thread while the timeout runs on the main thread.
    println("the latch is taken exactly once")
    val o9 = OldRead(EngineModel(0)); val n9 = NewRead(EngineModel(0))
    check("the first takeOver wins", n9.takeOver())
    check("the second takeOver loses", !n9.takeOver())
    check("old takes it once too", o9.takeOver() && !o9.takeOver())

    println(if (fails == 0) "PASS" else "FAILED ($fails)")
    if (fails != 0) kotlin.system.exitProcess(1)
}
