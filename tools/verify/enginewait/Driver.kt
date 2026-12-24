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

    println(if (fails == 0) "PASS" else "FAILED ($fails)")
    if (fails != 0) kotlin.system.exitProcess(1)
}
