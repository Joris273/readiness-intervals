package com.readiness.app

import com.readiness.app.domain.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Szenarien aus dem Alltag, jeweils über den echten Rechenkern ([evaluate]). Jede Erwartung hält
 * das gewollte Verhalten fest, wie es die Regeln in [ScoringParams] und die Hinweise in
 * [NoteCode] beschreiben. Weicht der Code davon ab, wird die Erwartung NICHT angepasst, sondern
 * der Befund im Bericht genannt.
 */
class ScenarioTest {

    private fun hasNote(r: ReadinessResult, c: NoteCode) = r.recommendation.notes.any { it.code == c }
    private fun comp(r: ReadinessResult, id: ComponentId) = r.components.first { it.id == id }
    private fun hrvLimit(r: ReadinessResult) = r.limitingFactors.any { it.component == ComponentId.HRV }

    // ------------------------------------------------------------ 1 Trainingslager

    /** Sechs Tage à 200 bei CTL 70: Form etwa −46 % — tief, aber ohne Messwert nur Gelb. */
    private val camp = alternatingWellness(ctl = 70.0, atl = 70.0).lastDays(6) { it.copy(ctl = 72.0, atl = 105.0) }
    private val campSessions = (1..6).map { ride(it, load = 200.0) }

    @Test fun trainingslagerOhneMesswertIstKeinRot() {
        val r = evaluate(campSessions, wl = camp)
        assertTrue("Form ${r.metrics.tsbPct}", (r.metrics.tsbPct ?: 0.0) < -35)
        assertNotEquals("Rot allein wegen Form", Verdict.RED, r.recommendation.verdict)
        assertTrue(hasNote(r, NoteCode.FORM_DEEP_UNCONFIRMED))
        assertFalse(hasNote(r, NoteCode.FORM_DEEP_FATIGUE))
    }

    @Test fun trainingslagerMitErhoehtemRuhepulsIstRot() {
        val r = evaluate(campSessions, wl = camp.today { it.copy(restingHr = 54.0) })
        assertEquals(Verdict.RED, r.recommendation.verdict)
        assertTrue(hasNote(r, NoteCode.FORM_DEEP_FATIGUE))
    }

    // ------------------------------------------------------------ 2 Taper

    @Test fun hoheFormBestraftNichtMehr() {
        val r = evaluate(wl = alternatingWellness(ctl = 60.0, atl = 40.0))
        assertTrue("Form ${r.metrics.tsbPct}", (r.metrics.tsbPct ?: 0.0) > 25)
        assertEquals(100, comp(r, ComponentId.FORM).sub)
        assertTrue(hasNote(r, NoteCode.FORM_VERY_HIGH))
    }

    // ------------------------------------------------------------ 3 Sättigungsmuster

    /* Sieben Tage im Schnitt −1,3 SD. Der heutige Einzelwert bleibt bei −0,4 SD: ein Einzelwert
       unter −1 SD gilt als akuter Einbruch (hrvAcuteDrop) und schließt die Sättigungsregel aus —
       das ist Absicht, aber nicht das Muster, das hier geprüft wird. */
    private val hrvDown = alternatingWellness().lastDays(7) { it.copy(hrv = hrvAtZ(-1.3)) }
        .today { it.copy(hrv = hrvAtZ(-0.4)) }

    @Test fun sättigungsmusterMitNiedrigemRuhepulsIstHinweisOhneDeckel() {
        val r = evaluate(wl = hrvDown.lastDays(7) { it.copy(restingHr = 45.0) })
        assertTrue(r.metrics.hrvLowRhrLow)
        assertFalse(r.metrics.hrvSuppressed)
        assertTrue(hasNote(r, NoteCode.HRV_LOW_RHR_LOW))
        assertFalse("Trend darf nicht deckeln", hasNote(r, NoteCode.HRV_BELOW_BAND))
        assertEquals(Verdict.GREEN, r.recommendation.verdict)
    }

    @Test fun gegenprobeMitNormalemRuhepulsIstUnterdrueckt() {
        val r = evaluate(wl = hrvDown)
        assertTrue(r.metrics.hrvSuppressed)
        assertFalse(r.metrics.hrvLowRhrLow)
        assertEquals(Verdict.AMBER, r.recommendation.verdict)
    }

    // ------------------------------------------------------------ 4 Infektmuster

    @Test fun infektmusterAnZweiMorgenInFolge() {
        val r = evaluate(wl = alternatingWellness().lastDays(2) { it.copy(hrv = hrvAtZ(-1.6), restingHr = 51.0) })
        assertTrue(r.metrics.infectionPattern)
        assertTrue(hasNote(r, NoteCode.INFECTION_PATTERN))
        assertNotEquals(Verdict.GREEN, r.recommendation.verdict)
    }

    @Test fun einzelnerMorgenIstKeinInfektmuster() {
        val r = evaluate(wl = alternatingWellness().today { it.copy(hrv = hrvAtZ(-1.6), restingHr = 51.0) })
        assertFalse(r.metrics.infectionPattern)
        assertFalse(hasNote(r, NoteCode.INFECTION_PATTERN))
    }

    // ------------------------------------------------------------ 5 Kaltstart

    @Test fun kaltstartLaeuftFuerAlleHistorienlaengen() {
        for (n in listOf(5, 10, 20, 30)) {
            val r = evaluate(wl = alternatingWellness(days = n))
            println("KALTSTART $n Tage: ${r.recommendation.verdict} base=${r.baseScore} notes=${r.recommendation.notes.map { it.code }}")
            assertNotEquals("$n Tage: kein Score-Absturz", Verdict.UNKNOWN, r.recommendation.verdict)
        }
    }

    /* Fünf Tage Historie: der Ruhepuls hat ein Mittel (ab drei Werten), aber noch keine eigene
       Streuung (ab RhrParams.minValues). Ohne belastbare Basis gibt es kein GRÜN. */
    @Test fun kaltstartOhneBasisIstNichtGruen() {
        val r = evaluate(wl = alternatingWellness(days = 5))
        assertNotEquals(Verdict.GREEN, r.recommendation.verdict)
        assertTrue(hasNote(r, NoteCode.INSUFFICIENT_PHYSIOLOGY))
    }

    @Test fun vorlaeufigesBandLoestKeineDeckelungAus() {
        val r = evaluate(wl = alternatingWellness(days = 10).today { it.copy(hrv = hrvAtZ(-3.0)) })
        assertTrue(r.metrics.hrvBandProvisional)
        assertFalse("kein HRV-Befund aus vorläufigem Band", hrvLimit(r))
    }

    // ------------------------------------------------------------ 6 Großer Umfangstag

    @Test fun grosserUmfangstagMitUnauffaelligenMarkernIstFreigegeben() {
        val r = evaluate(listOf(ride(1, load = 130.0)), wl = alternatingWellness(ctl = 60.0, atl = 60.0))
        assertTrue(hasNote(r, NoteCode.BIG_DAY_RECOVERED))
        assertEquals(Verdict.GREEN, r.recommendation.verdict)
    }

    @Test fun grosserUmfangstagMitAuffaelligenMarkernIstAmber() {
        val wl = alternatingWellness(ctl = 60.0, atl = 60.0).today { it.copy(hrv = hrvAtZ(-1.6), restingHr = 51.0) }
        val r = evaluate(listOf(ride(1, load = 130.0)), wl = wl)
        assertEquals(Verdict.AMBER, r.recommendation.verdict)
        assertTrue(hasNote(r, NoteCode.BIG_DAY_YESTERDAY))
    }

    // ------------------------------------------------------------ 7 Morgenlage

    @Test fun morgenlageBleibtNachHeutigerEinheitGleich() {
        val before = evaluate(listOf(intervals(1), intervals(2)), wl = wellnessSeries())
        val after = evaluate(listOf(intervals(0), intervals(1), intervals(2)),
            wl = wellnessSeries().today { it.copy(ctl = 58.5, atl = 66.0) })
        assertEquals(before.recommendation.morning, after.recommendation.morning)
        assertEquals(before.baseScore, after.baseScore)
    }

    // ------------------------------------------------------------ 8 Veraltete Form-Zeile

    @Test fun veralteteFormZeileIstMarkiertUndErzeugtKeinRot() {
        val wl = alternatingWellness(ctl = 60.0, atl = 100.0).mapIndexed { i, w ->
            if (i >= 120 - 3) w.copy(ctl = null, atl = null) else w   // die letzten drei Tage ohne CTL/ATL
        }
        val r = evaluate(wl = wl)
        val form = comp(r, ComponentId.FORM)
        assertNull("Form-Teilscore bei veralteter Zeile", form.sub)
        assertTrue("als veraltet markiert", form.stale)
        assertFalse(hasNote(r, NoteCode.FORM_DEEP_FATIGUE))
        assertNotEquals(Verdict.RED, r.recommendation.verdict)
    }
}
