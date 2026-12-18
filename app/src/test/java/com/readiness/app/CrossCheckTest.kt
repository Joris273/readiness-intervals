package com.readiness.app

import com.readiness.app.domain.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-End-Szenarien der Empfehlung: Erholungsmarker und Störfaktoren.
 *
 * Ursprünglich der Cross-Check gegen den JS-Prototyp. Geprüft wird das VERDIKT, nicht der
 * deutsche Titel — die Texte sind Darstellung und dürfen sich ändern, ohne dass die
 * wissenschaftliche Prüfung bricht.
 */
class CrossCheckTest {

    @Test fun normalTagIstGruen() =
        assertVerdict("Normaltag", Verdict.GREEN, evaluate())

    // ---- HRV bei realistischer Streuung (SD 0,08 in Ln-Einheiten) ----

    /* Der Kern der Korrektur: ein einzelner, mäßig niedriger Tag ist Rauschen. Früher
       deckelte schon −0,5 SWC — das traf rund jeden dritten normalen Tag. */
    @Test fun einzelnerMaessigerEinbruchBleibtGruen() {
        val wl = alternatingWellness().today { it.copy(hrv = hrvAtZ(-1.2)) }
        assertVerdict("HRV −1,2 SD an einem Tag", Verdict.GREEN, evaluate(wl = wl))
    }

    @Test fun deutlicherEinzeleinbruchDeckeltAufGrundlage() {
        val wl = alternatingWellness().today { it.copy(hrv = hrvAtZ(-3.0)) }
        assertVerdict("HRV −3 SD allein", Verdict.AMBER, evaluate(wl = wl))
    }

    @Test fun deutlicherEinbruchMitRuhepulsErzwingtRuhetag() {
        val wl = alternatingWellness().today { it.copy(hrv = hrvAtZ(-3.0), restingHr = 52.0) }
        assertVerdict("HRV −3 SD + Ruhepuls +4", Verdict.RED, evaluate(wl = wl))
    }

    /* Plews: das fallende 7-Tage-Mittel ist das Signal, auch wenn kein Einzeltag auffällt. */
    @Test fun abfallenderTrendDeckelt() {
        val wl = alternatingWellness().lastDays(5) { it.copy(hrv = hrvAtZ(-1.4)) }
        val r = evaluate(wl = wl)
        assertVerdict("5 Tage −1,4 SD", Verdict.AMBER, r)
        assertTrue(r.metrics.hrvSuppressed)
    }

    /* Zahl und Ampel müssen dasselbe sagen: 7-Tage-Mittel unter dem Band, der heutige Wert
       aber wieder normal — früher volle 100 Punkte für die HRV neben einer gelben Ampel. */
    @Test fun abgesenkterTrendStehtAuchImTeilscore() {
        val wl = alternatingWellness().mapIndexed { i, w -> if (i in 114..118) w.copy(hrv = hrvAtZ(-2.0)) else w }
        val r = evaluate(wl = wl)
        assertTrue(r.metrics.hrvSuppressed)
        assertTrue("Tageswert unauffällig: z=${r.metrics.hrvZ}", r.metrics.hrvZ!! > -0.5)
        val sub = r.components.first { it.id == ComponentId.HRV }.sub!!
        assertTrue("HRV-Teilscore $sub", sub <= 60)
        assertVerdict("Trend unten, Tageswert normal", Verdict.AMBER, r)
    }

    /* Le Meur 2013: hohes 7-Tage-Mittel (+1,6 SD) ist allein gute Erholung. Verdächtig wird es
       erst mit Kontext — hier die Last (Form unter −25 % bei CTL 60 / ATL 78, also −30 %).
       Die Form bleibt dabei über −35 %, damit nicht die Form-Regel die Ampel entscheidet. */
    @Test fun hoheHrvUnterHoherLastIstVerdaechtig() {
        val wl = alternatingWellness(ctl = 60.0, atl = 78.0).lastDays(7) { it.copy(hrv = hrvAtZ(1.6)) }
        val r = evaluate(wl = wl)
        assertTrue("Form ${r.metrics.tsbPct}", (r.metrics.tsbPct ?: 0.0) in -35.0..-25.0)
        assertTrue("Sättigungsregel greift", r.metrics.hrvSaturation)
        assertTrue(hasNote(r, NoteCode.HRV_SATURATION))
        assertTrue((r.components.first { it.id == ComponentId.HRV }.sub ?: 100) <= 80)
        assertFalse(r.recommendation.verdict == Verdict.GREEN)
    }

    /* Gegenprobe: dieselbe hohe HRV, aber ohne Kontext (Form neutral, Ruhepuls und Befinden normal). */
    @Test fun hoheHrvOhneLastkontextLoestSaettigungNichtAus() {
        val wl = alternatingWellness(ctl = 60.0, atl = 60.0).lastDays(7) { it.copy(hrv = hrvAtZ(1.6)) }
        val r = evaluate(wl = wl)
        assertFalse(r.metrics.hrvSaturation)
        assertFalse(hasNote(r, NoteCode.HRV_SATURATION))
        assertEquals(Verdict.GREEN, r.recommendation.verdict)
    }

    private fun hasNote(r: ReadinessResult, c: NoteCode) = r.recommendation.notes.any { it.code == c }

    @Test fun hoheHrvOhneKontextBleibtGut() {
        val wl = alternatingWellness().lastDays(7) { it.copy(hrv = hrvAtZ(1.6)) }
        val r = evaluate(wl = wl)
        assertFalse(r.metrics.hrvSaturation)
        assertVerdict("HRV hoch, Last normal", Verdict.GREEN, r)
    }

    @Test fun kurzeHistorieLoestNichtsAus() {
        val wl = alternatingWellness(days = 12).today { it.copy(hrv = hrvAtZ(-3.0)) }
        val r = evaluate(wl = wl)
        assertTrue(r.metrics.hrvBandProvisional)
        assertTrue(r.limitingFactors.none { it.component == ComponentId.HRV })
    }

    /* Ein einzelner Artefaktwert im Referenzfenster darf das Band nicht aufblähen. */
    @Test fun ausreisserImReferenzfensterWirdGekappt() {
        val clean = evaluate(wl = alternatingWellness())
        val spiked = evaluate(wl = alternatingWellness().mapIndexed { i, w -> if (i == 100) w.copy(hrv = 150.0) else w })
        val sdClean = clean.metrics.hrvLnSd!!; val sdSpiked = spiked.metrics.hrvLnSd!!
        assertTrue("SD $sdClean → $sdSpiked", sdSpiked < sdClean * 1.1)
    }

    // ---- Konstante Reihen (SD-Floor) ----

    @Test fun hrvEinbruchAlleinDeckeltAufGrundlage() {
        val supp = wellnessSeries().today { it.copy(hrv = 38.0) }
        assertVerdict("HRV −14 % allein", Verdict.AMBER, evaluate(wl = supp))
    }

    /* Tiefe Form allein ist eine Rechengröße aus der Last. Rot wird sie erst, wenn ein
       Messwert die Ermüdung bestätigt (Trainingslager: sonst ab Tag 4 täglich Rot). */
    @Test fun tiefeErmuedungOhneBestaetigungNurGrundlage() {
        val r = evaluate(wl = wellnessSeries(ctl = 60.0, atl = 85.0))
        assertVerdict("TSB −25 bei CTL 60 (−42 %), Messwerte unauffällig", Verdict.AMBER, r)
        assertTrue(r.recommendation.notes.any { it.code == NoteCode.FORM_DEEP_UNCONFIRMED })
    }

    @Test fun tiefeErmuedungMitBestaetigungErzwingtRuhetag() {
        val r = evaluate(wl = wellnessSeries(ctl = 60.0, atl = 85.0).today { it.copy(restingHr = 48.0) })
        assertVerdict("TSB −25 bei CTL 60 (−42 %), Ruhepuls +6 bpm", Verdict.RED, r)
        assertTrue(r.recommendation.notes.any { it.code == NoteCode.FORM_DEEP_FATIGUE })
    }

    // ---- Form relativ zur Fitness ----

    /* TSB −20 ist bei CTL 100 normaler Aufbaualltag (−20 %) — früher pauschal ROT. */
    @Test fun gleicherTsbBeiHoherFitnessKeinRuhetag() {
        val r = evaluate(wl = wellnessSeries(ctl = 100.0, atl = 120.0))
        assertEquals(-20.0, r.metrics.tsbPct!!, 0.01)
        assertFalse(r.recommendation.verdict == Verdict.RED)
    }

    /* Derselbe absolute TSB bei niedriger Fitness ist die Hälfte der CTL: tiefe Ermüdung. */
    @Test fun gleicherTsbBeiNiedrigerFitnessRuhetag() {
        assertVerdict("CTL 40 / ATL 60 (−50 %), Ruhepuls erhöht", Verdict.RED,
            evaluate(wl = wellnessSeries(ctl = 40.0, atl = 60.0).today { it.copy(restingHr = 48.0) }))
        assertVerdict("CTL 40 / ATL 60 (−50 %), Messwerte unauffällig", Verdict.AMBER,
            evaluate(wl = wellnessSeries(ctl = 40.0, atl = 60.0)))
    }

    /* Die heutige Zeile enthält nach dem Hochladen die heutige Einheit. Der Morgen-Score
       darf sich dadurch nicht ändern — er beschreibt die Bereitschaft VOR dem Training. */
    @Test fun heutigesTrainingAendertDenMorgenscoreNicht() {
        val morning = evaluate(wl = wellnessSeries())
        val afterRide = evaluate(listOf(intervals(0)), wl = wellnessSeries().today { it.copy(ctl = 58.5, atl = 66.0) })
        assertEquals(morning.baseScore, afterRide.baseScore)
        assertEquals(morning.metrics.tsb, afterRide.metrics.tsb)
        assertEquals(morning.recommendation.morning, afterRide.recommendation.morning)
    }

    /* Lage am Gerät, 10.12. früh: intervals.icu trägt die Last der GEPLANTEN Einheit (40) samt
       prognostizierter CTL/ATL in die heutige Zeile ein, hochgeladen ist nichts. Kein „erledigt",
       dieselbe Bewertung wie ohne Plan, und das Diagramm zeigt für heute keine Last. */
    @Test fun geplanteEinheitIstNichtErledigt() {
        val ohnePlan = evaluate(wl = wellnessSeries())
        val mitPlan = evaluate(wl = wellnessSeries().today { it.copy(load = 40.0, ctl = 56.9, atl = 52.9) })
        assertFalse(mitPlan.loadHistory.trainedToday)
        assertTrue(mitPlan.recommendation.verdict != Verdict.DONE)
        assertEquals(ohnePlan.recommendation.verdict, mitPlan.recommendation.verdict)
        assertEquals(ohnePlan.baseScore, mitPlan.baseScore)
        assertEquals(0.0, mitPlan.chart.last().load, 1e-9)
        assertEquals(ohnePlan.progression.ctlNow, mitPlan.progression.ctlNow)
    }

    /* Und umgekehrt die Lage vom 09.12.: 30 min lockere Rolle am Morgen hochgeladen → erledigt. */
    @Test fun lockereRolleAmMorgenIstErledigt() {
        val r = evaluate(listOf(ride(0, 11.0, 0.55, 1800.0, mapOf(1 to 1800), "VirtualRide")),
            wl = wellnessSeries().today { it.copy(load = 11.0) })
        assertEquals(Verdict.DONE, r.recommendation.verdict)
        assertFalse(r.loadHistory.hardToday)
        assertEquals(Verdict.GREEN, r.recommendation.morning)
    }

    private val low = wellnessSeries().today { it.copy(hrv = 32.0, restingHr = 47.0, sleepScore = 58.0) }

    @Test fun alkoholMildertAufGrundlage() = assertVerdict("Alkohol (extern)", Verdict.AMBER,
        evaluate(cfg = AnalysisConfig(confounders = mapOf(d(0) to listOf("alcohol"))), wl = low))

    @Test fun krankheitErzwingtRuhetag() = assertVerdict("Krankheit", Verdict.RED,
        evaluate(cfg = AnalysisConfig(confounders = mapOf(d(0) to listOf("illness"))), wl = low))

    @Test fun krankheitAuchBeiSonstGruen() = assertVerdict("Krankheit bei sonst grün", Verdict.RED,
        evaluate(cfg = AnalysisConfig(confounders = mapOf(d(0) to listOf("illness")))))

    private val hrvOnly = wellnessSeries().today { it.copy(hrv = 32.0) }

    @Test fun artefaktFaelltAusDerGewichtung() = assertVerdict("Messartefakt", Verdict.GREEN,
        evaluate(cfg = AnalysisConfig(confounders = mapOf(d(0) to listOf("artifact"))), wl = hrvOnly))

    @Test fun gleicherTagOhneMarkierung() =
        assertVerdict("Gleicher Tag ohne Markierung", Verdict.AMBER, evaluate(wl = hrvOnly))
}
