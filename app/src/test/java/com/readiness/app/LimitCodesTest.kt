package com.readiness.app

import com.readiness.app.domain.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bisher ungeprüfte Begrenzungsgründe ([LimitCode]), der Wochentrend als Hinweis und die exakten
 * Ampelgrenzen des Basiswerts. Die Grenzen werden direkt über [ScoreEngine.buildRecommendation]
 * geprüft, weil ein Gesamtszenario den Basiswert nicht exakt auf 78 oder 58 bringt.
 */
class LimitCodesTest {

    private fun limit(r: ReadinessResult, code: LimitCode) = r.limitingFactors.firstOrNull { it.code == code }
    private fun hasNote(r: ReadinessResult, c: NoteCode) = r.recommendation.notes.any { it.code == c }

    // ---- HRV_BELOW: Tageswert 2 bis 2,75 SD unter der Basis ----

    @Test fun hrvUnterBandDeckeltAufAmber() {
        val r = evaluate(wl = alternatingWellness().today { it.copy(hrv = hrvAtZ(-2.2)) })
        val l = limit(r, LimitCode.HRV_BELOW)
        assertTrue("HRV_BELOW fehlt: ${r.limitingFactors}", l != null)
        assertEquals(Severity.AMBER, l!!.severity)
        assertEquals(2.2, l.value, 0.1)
        assertEquals(null, limit(r, LimitCode.HRV_STRONG))
        assertEquals(Verdict.AMBER, r.recommendation.verdict)
    }

    // ---- SLEEP_FLOOR: Wochenschnitt unter 6 h (AMBER), unter 5 h (ROT) ----

    @Test fun schlafWochenschnittUnterSechsStundenIstAmber() {
        val r = evaluate(wl = wellnessSeries(sleepSec = 7.5 * 3600).lastDays(7) { it.copy(sleepSeconds = 5.5 * 3600) })
        assertEquals(Severity.AMBER, limit(r, LimitCode.SLEEP_FLOOR)!!.severity)
        assertEquals(Verdict.AMBER, r.recommendation.verdict)
    }

    @Test fun schlafWochenschnittUnterFuenfStundenIstRot() {
        val r = evaluate(wl = wellnessSeries(sleepSec = 7.5 * 3600).lastDays(7) { it.copy(sleepSeconds = 4.5 * 3600) })
        assertEquals(Severity.RED, limit(r, LimitCode.SLEEP_FLOOR)!!.severity)
        assertEquals(Verdict.RED, r.recommendation.verdict)
    }

    // ---- SLEEP_DEFICIT: Defizit nur mit bestätigendem Marker ----

    /* Sieben Nächte à 6,5 h gegen einen Bedarf von 7,5 h: ein Defizit von einer Stunde. Ohne
       Bestätigung bleibt es Information; mit erhöhtem Ruhepuls am Messtag deckelt es auf Gelb. */
    @Test fun schlafdefizitMitRuhepulsIstAmber() {
        val wl = alternatingWellness().lastDays(7) { it.copy(sleepSeconds = 6.5 * 3600) }
            .today { it.copy(restingHr = 51.0) }
        val r = evaluate(wl = wl)
        val l = limit(r, LimitCode.SLEEP_DEFICIT)
        assertTrue("SLEEP_DEFICIT fehlt: ${r.limitingFactors}", l != null)
        assertEquals(Severity.AMBER, l!!.severity)
        assertTrue(l.corroborators.contains(Corroborator.RHR_ELEVATED))
        assertEquals(Verdict.AMBER, r.recommendation.verdict)
    }

    @Test fun schlafdefizitOhneBestaetigungIstKeinLimit() {
        val r = evaluate(wl = alternatingWellness().lastDays(7) { it.copy(sleepSeconds = 6.5 * 3600) })
        assertEquals(null, limit(r, LimitCode.SLEEP_DEFICIT))
    }

    // ---- HRV_WEEK_ALARM: Wochenmittel 1,5 SD unter den vier Wochen davor ----

    @Test fun wochentrendAlarmIstPlanungssignal() {
        val r = evaluate(wl = alternatingWellness().lastDays(7) { it.copy(hrv = hrvAtZ(-1.0)) })
        assertTrue("Wochenalarm", r.metrics.hrvWeekAlarm)
        assertTrue(hasNote(r, NoteCode.HRV_WEEK_ALARM))
    }

    // ---- Ampelgrenzen des Basiswerts (exakt) ----

    private fun verdictFor(score: Int, base: Int): Verdict {
        val lh = LoadHistoryAnalyzer.analyze(emptyList(), 40.0, false, TODAY)
        val comps = listOf(ScoreComponent(ComponentId.RHR, 0.10, 100))   // autonomer Befund vorhanden
        // rhrZ gesetzt: der Ruhepuls ist gegen eine belastbare eigene Streuung gelesen (Voraussetzung für GRÜN)
        return ScoreEngine.buildRecommendation(score, Metrics(rhrZ = 0.0), lh, emptyList(), comps, base).morning
    }

    @Test fun gruenAbBasiswert78() {
        assertEquals(Verdict.GREEN, verdictFor(78, 78))
        assertEquals(Verdict.AMBER, verdictFor(77, 77))
    }

    @Test fun gelbAbBasiswert58() {
        assertEquals(Verdict.AMBER, verdictFor(58, 58))
        assertEquals(Verdict.RED, verdictFor(57, 57))
    }

    /* Die Ampel richtet sich nach dem BASISWERT, nicht nach der Anzeige: eine Belastung, die den
       angezeigten Wert auf 60 senkt, ändert die Farbe bei Basis 78 nicht. */
    @Test fun ampelFolgtDemBasiswertNichtDerAnzeige() {
        assertEquals(Verdict.GREEN, verdictFor(60, 78))
        assertFalse(verdictFor(60, 78) == Verdict.AMBER)
    }
}
