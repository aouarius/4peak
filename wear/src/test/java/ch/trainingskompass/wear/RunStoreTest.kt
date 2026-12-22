package ch.trainingskompass.wear

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Ein laufendes Training darf bei Absturz, Neustart oder fehlender Verbindung nicht verloren gehen. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class RunStoreTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun item(id: String, warm: List<Pair<Double, Int>> = emptyList()) =
        Item(id, id, false, "", 3, "6–10", 120, 60.0, false, false, 2.5, warmSets = warm)

    private fun session() = Session(
        "2026-12-21", "Ganzkörper A", false, listOf(item("bench", listOf(20.0 to 10)), item("row"), item("curl")),
        Warmup(6, listOf(WarmType("cardio", "Cardio", true, listOf("Rudergerät" to "locker")))),
    )

    @Test fun setCoach() {
        assertEquals(null, setAdvice(60.0, 8, 0, "6–10", 2.5))
        assertEquals(55.0, setAdvice(60.0, 4, 0, "6–10", 2.5)!!, 0.0)
        assertEquals(57.5, setAdvice(60.0, 7, 60, "6–10", 2.5)!!, 0.0)
        assertEquals(65.0, setAdvice(60.0, 13, 0, "6–10", 2.5)!!, 0.0)
        assertEquals(null, setAdvice(0.0, 3, 0, "6–10", 2.5))
        val r = Run(session()).apply { endWarmup(true); logSet(); reps = 4; logSet() }
        assertEquals(55.0, r.advice!!, 0.0)
        r.takeAdvice()
        assertEquals(55.0, r.weight, 0.0)
        assertEquals(6, r.reps)
        assertEquals(null, r.advice)
    }

    @Test fun runSurvivesRestart() {
        val r = Run(session()).apply { endWarmup(true); logSet(); logSet(); next(); logSet(); }
        Store.saveRun(ctx, r)
        val b = Store.loadRun(ctx)!!
        assertEquals(r.session, b.session)
        assertEquals(r.startedAt, b.startedAt)
        assertEquals(r.index, b.index)
        assertEquals(r.setNo, b.setNo)
        assertEquals(r.items.map { it.id }, b.items.map { it.id })
        assertEquals(r.toJson(0, 0, 0, 1).toString(), b.toJson(0, 0, 0, 1).toString())
        assertFalse(b.warmPhase)
        Store.clearRun(ctx)
        assertEquals(null, Store.loadRun(ctx))
    }

    @Test fun reorderedRunKeepsPosition() {
        val r = Run(session()).apply { endWarmup(true); doNow(2) }
        val b = Run.fromStore(r.toStore().toString())!!
        assertEquals("curl", b.item?.id)
    }

    @Test fun pendingStaysUntilRemoved() {
        Store.addPending(ctx, "/log/a", "{\"x\":1}")
        Store.addPending(ctx, "/log/b", "{}")
        Store.removePending(ctx, "/log/b")
        assertEquals(mapOf("/log/a" to "{\"x\":1}"), Store.pending(ctx))
    }

    @Test fun staleEndFromPhoneIsIgnored() {
        WatchActivity.runDate = "2026-12-21"
        WatchActivity.runStart = 1000
        fun end(t: Long, saved: Boolean, discard: Boolean = false) =
            JSONObject().put("date", "2026-12-21").put("end", true).put("t", t).put("saved", saved).put("discard", discard)
        assertFalse(WatchActivity.endsRun(end(999, true)))
        assertFalse(WatchActivity.endsRun(end(2000, false)))
        assertTrue(WatchActivity.endsRun(end(2000, true)))
        assertTrue(WatchActivity.endsRun(end(2000, false, discard = true)))
        WatchActivity.runDate = null
    }
}
