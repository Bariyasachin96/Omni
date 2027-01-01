// THE GENERATION -> ORDER -> STOP CONTRACT (2026-12-30, 0161a).
//
// InAppVoices.kt is executed by no harness: eight harnesses declare their own `object InAppVoices` and every one of
// them is a stand-in (tools/ci/standins.sh now fails any that does not say so). So nothing has ever asked the four
// questions a person with a Stop button asks:
//
//   stop before start   a stop arrives for a generation that never spoke: does it end the NEXT utterance?
//   stop, nothing on    a stop with no request in flight: does it throw, or leave the line somewhere odd?
//   stop then next      the next utterance after a stop: is it alive, and is its sound untouched?
//   two stops           does a second, lower stop move the line back?
//
// And one the packing in orderOf exists for: an OLD service instance's stop must not reach a NEW instance's sound.
//
// WHAT IS LIFTED (gen.py): stoppedThrough, stopped, markStopped (InAppPlayer.kt), isInApp and stop (InAppVoices.kt),
// orderOf (EasyVoiceTtsService.kt). WHAT IS AN INPUT: instanceSerial (which instance is speaking), and
// PiperEngine.stop, which is a RECORDER - what it does with the order is PiperEngine's and inappplayer's subject.
class Rec { val orders = ArrayList<Long>(); fun stop(order: Long) { orders.add(order) } }

// THE APP'S OWN ID, as app/build.gradle.kts declares it (applicationId = "com.sachinbaria.easyvoice"). It is here
// because PiperVoices.ENGINE is built from it, and the in-app engine's package name must be the app's, not a string
// this harness chose.
object BuildConfig { const val APPLICATION_ID = "com.sachinbaria.easyvoice" }

// THE ENGINE, AS A RECORDER: what PiperEngine.stop does with the order - terminating an inference, flushing a track -
// is PiperEngine's and inappplayer's subject. What is asserted here is the order that reaches it and the predicate
// that decides whether a request lives or dies.
// It calls the app's own markStopped first, because that IS PiperEngine.stop's first act (`player.markStopped(order)`)
// and it is the line the whole predicate hangs on. What is left out is the engine's own work - terminating a running
// inference and flushing the track - which is a recorder here and a subject elsewhere. A stop that did not move the
// line would be a different program, not a smaller one.
object PiperEngine { fun stop(order: Long) { App.markStopped(order); App.engine.stop(order) } }

// PHONON'S ENGINE, THE SAME KIND OF RECORDER (2027-01-01). InAppVoices.stop now routes to one of two in-app engines, so
// the harness has to provide both names. What PhononEngine.stop does with the order - ending a synthesis, releasing a
// player - is PhononEngine's and phononfiles' subject; what is asserted here is the order that reaches it, which is why
// it records exactly as PiperEngine does, through the app's own markStopped first.
object PhononEngine { fun stop(order: Long) { App.markStopped(order); App.phonon.stop(order) } }

object App {
    // WHICH SERVICE INSTANCE IS SPEAKING, as an input: the real field is `nextInstanceSerial.incrementAndGet()`.
    var instanceSerial = 1L
    val engine = Rec()
    // PHONON'S ORDERS ARE KEPT APART FROM PIPER'S (2027-01-01), so a case can say WHICH engine a stop reached. One shared
    // recorder would let a stop routed to the wrong engine pass as the right one.
    val phonon = Rec()
    fun stopOrder(order: Long) { engine.stop(order) }
//APP//
}

// THE LINE IS ONE PIECE OF APP STATE, SHARED BY EVERY CASE (2026-12-30, 0161a). The first version of this driver let
// it carry over between cases, so a case that stopped at generation 9 left the next case's generation 6 dead and it
// failed for the wrong reason - the same leak 0160's ask had, in a different variable. Each case starts by putting the
// line back where the app starts it (Long.MIN_VALUE, InAppPlayer.kt:63) through the app's own field.
var bad = 0
var cases = 0
fun check(what: String, ok: Boolean) { if (!ok) { println("FAIL " + what); bad++ } }

fun main() {
    // ---- WHICH ENGINE A STOP REACHES (2027-01-01) ----
    // InAppVoices.stop hands the order to PhononVoices.routeInApp, which picks by name and throws on a name that is
    // neither. Both arms are asked, because a route tested only on the arm that already worked says nothing about the
    // one that was just added.
    run {
        App.stoppedThrough = Long.MIN_VALUE
        App.engine.orders.clear(); App.phonon.orders.clear()
        App.stop(PiperVoices.ENGINE, App.orderOf(4))
        check("a stop for Piper's engine reaches Piper's", App.engine.orders == listOf(App.orderOf(4)))
        check("and not Phonon's", App.phonon.orders.isEmpty())
        App.stoppedThrough = Long.MIN_VALUE
        App.engine.orders.clear(); App.phonon.orders.clear()
        // A HARNESS REPORTS, IT DOES NOT CRASH (2027-01-01): the route throws for a name it does not know, and an
        // uncaught throw would end the process with a stack trace instead of a FAIL line that says which case it was.
        val threw = try { App.stop(PhononVoices.ENGINE, App.orderOf(9)); null } catch (ex: Throwable) { ex }
        check("a stop for Phonon's engine reaches Phonon's" + (threw?.let { " (threw " + it + ")" } ?: ""),
              threw == null && App.phonon.orders == listOf(App.orderOf(9)))
        check("and not Piper's", App.engine.orders.isEmpty())
        cases++
    }

    // ---- stop before start, and stop with nothing playing: the same call, two questions ----
    run {
        App.instanceSerial = 7L
        App.engine.orders.clear()
        App.stoppedThrough = Long.MIN_VALUE
        // THE STATE BEFORE ANY STOP: nothing is dead, because nothing has been stopped.
        check("before any stop, a request at generation 1 is alive", !App.stopped(App.orderOf(1)))
        App.stop(PiperVoices.ENGINE, App.orderOf(5))
        cases++
        // the order that reached the engine is the generation's own order, not a sentinel
        check("stop hands the engine the generation's order, not a whole-range stop",
            App.engine.orders == listOf(App.orderOf(5)))
        // a request from before the stop is dead: that is what the person asked for
        check("a request at the stopped generation is dead", App.stopped(App.orderOf(5)))
        check("a request older than the stopped generation is dead", App.stopped(App.orderOf(4)))
        // THE NEXT UTTERANCE IS NOT: this is the case a stop that ignores the generation breaks
        check("the NEXT utterance is alive after a stop", !App.stopped(App.orderOf(6)))
    }

    // ---- stop, nothing on: no request in flight, so nothing to end and nothing to throw ----
    run {
        App.instanceSerial = 7L
        App.engine.orders.clear()
        App.stoppedThrough = Long.MIN_VALUE
        var threw = false
        try { App.stop(PiperVoices.ENGINE, App.orderOf(9)) } catch (ex: Throwable) { threw = true }
        cases++
        check("a stop with nothing playing does not throw", !threw)
        check("a stop with nothing playing still records its order", App.engine.orders == listOf(App.orderOf(9)))
        check("and the line is where the stop put it", App.stopped(App.orderOf(9)) && !App.stopped(App.orderOf(10)))
    }

    // ---- stop then next: the next utterance runs, and a stop for a package that is not the in-app engine is a no-op ----
    run {
        App.instanceSerial = 7L
        App.engine.orders.clear()
        App.stoppedThrough = Long.MIN_VALUE
        App.stop("com.example.tts", App.orderOf(5))
        cases++
        check("a stop for another engine reaches no in-app engine at all", App.engine.orders.isEmpty())
        App.stop(PiperVoices.ENGINE, App.orderOf(5))
        check("stop then next: the next utterance is alive", !App.stopped(App.orderOf(6)))
        check("stop then next: the stopped one stays dead", App.stopped(App.orderOf(5)))
    }

    // ---- two stops: the second, lower one must not move the line back ----
    run {
        App.instanceSerial = 7L
        App.engine.orders.clear()
        App.stoppedThrough = Long.MIN_VALUE
        App.stop(PiperVoices.ENGINE, App.orderOf(5))
        App.stop(PiperVoices.ENGINE, App.orderOf(5))
        cases++
        check("two identical stops leave the same line", App.stopped(App.orderOf(5)) && !App.stopped(App.orderOf(6)))
        App.stop(PiperVoices.ENGINE, App.orderOf(3))
        cases++
        // A LOWER STOP CANNOT UN-STOP ANYTHING: generation 5 stays dead, generation 6 stays alive.
        check("a second, lower stop does not move the line back", App.stopped(App.orderOf(5)))
        check("a second, lower stop does not un-stop the next utterance", !App.stopped(App.orderOf(6)))
    }

    // ---- the instance serial: an old instance's stop cannot reach a new instance's sound ----
    run {
        App.instanceSerial = 1L
        App.engine.orders.clear()
        App.stoppedThrough = Long.MIN_VALUE
        val oldHigh = App.orderOf(99)
        App.stop(PiperVoices.ENGINE, oldHigh)
        App.instanceSerial = 2L
        val newLow = App.orderOf(1)
        cases++
        check("an old instance's stop is below a new instance's first generation", oldHigh < newLow)
        check("a new instance's first generation is alive after the old instance's stop", !App.stopped(newLow))
        // and the new instance's own stop does reach its own requests
        App.stop(PiperVoices.ENGINE, newLow)
        check("the new instance's own stop reaches its own request", App.stopped(newLow))
    }

    println("$cases cases: stop before start, stop with nothing playing, stop then next, two stops, two instances")
    println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") + " inappvoices cases=$cases wrong=$bad")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}
