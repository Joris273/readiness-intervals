package com.readiness.app

import com.readiness.app.domain.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Zonenparser und Belastungserkennung (harte Reize, Serien, Blockgrenze). */
class LoadHistoryTest {

    @Test fun sweetSpotBandZaehltNichtMit() {
        val zt = listOf(
            Zones.ZoneEntry("Z1", null, 3216), Zones.ZoneEntry("Z2", null, 1731),
            Zones.ZoneEntry("Z3", null, 837), Zones.ZoneEntry("Z4", null, 237),
            Zones.ZoneEntry("Z5", null, 85), Zones.ZoneEntry("Z6", null, 50),
            Zones.ZoneEntry("Z7", null, 4), Zones.ZoneEntry("SS", null, 396))
        val p = Zones.parseZoneSeconds(zt)
        assertEquals(237, Zones.secondsWhere(p) { it == 4 })
        assertEquals(139, Zones.secondsWhere(p) { it >= 5 })
        assertEquals(54, Zones.secondsWhere(p) { it >= 6 })
        assertEquals(6160, Zones.secondsWhere(p) { it >= 1 })
    }

    /* Bei unauffälligen Markern ist ein zweiter Qualitätstag zulässig — die starre
       48-Stunden-Regel widersprach der Blockperiodisierungs- und HRV-Steuerungsliteratur. */
    @Test fun gesternIntervalleMarkerUnauffaellig() =
        assertVerdict("Gestern Intervalle", Verdict.GREEN, evaluate(listOf(intervals(1))))

    @Test fun gesternIntervalleRuhepulsErhoeht() = assertVerdict("Gestern Intervalle, RHR +3", Verdict.AMBER,
        evaluate(listOf(intervals(1)), wl = wellnessSeries().today { it.copy(restingHr = 45.0) }))

    @Test fun dreiQualitaetstageInFolge() =
        assertVerdict("Drei Qualitätstage", Verdict.AMBER, evaluate((1..3).map { intervals(it) }))

    @Test fun socialRideIstKeinHarterReiz() = assertVerdict("Social Ride", Verdict.GREEN,
        evaluate(listOf(ride(1, 60.0, 0.68, 10800.0, mapOf(2 to 8000, 4 to 1320, 5 to 240)))))

    @Test fun eBikeZaehltNicht() = assertVerdict("E-Bike", Verdict.GREEN,
        evaluate(listOf(ride(1, 9.0, 0.92, 1500.0, mapOf(4 to 400, 5 to 900), "EBikeRide"))))

    @Test fun lockererDauerlauf() = assertVerdict("Dauerlauf 30 min Z4", Verdict.GREEN,
        evaluate(listOf(ride(1, 55.0, 0.78, 3000.0, mapOf(4 to 1800), "Run"))))

    @Test fun laufintervalleMarkerUnauffaellig() = assertVerdict("Laufintervalle", Verdict.GREEN,
        evaluate(listOf(ride(1, 70.0, 0.92, 3600.0, mapOf(4 to 600, 5 to 1080), "Run"))))

    /* Sechs gleichförmige Tage: Serie UND hohe Monotonie. Beides sind Merkmale der Belastung,
       kein Messwert — der Ruhetag ist fällig (Gelb), aber bei unauffälligen Markern nicht
       erzwungen. Früher war das Rot: dieselbe Last zählte doppelt. */
    @Test fun sechsMonotoneTrainingstageMachenRuhetagFaellig() {
        val r = evaluate((1..6).map { ride(it, 90.0, 0.75, 5400.0, mapOf(2 to 5000, 4 to 200)) })
        assertTrue(r.loadHistory.restDayDue)
        assertTrue(!r.loadHistory.forceRest)
        assertVerdict("6 monotone Tage", Verdict.AMBER, r)
    }

    /* Erzwungen wird der Ruhetag erst, wenn ein Messwert die Belastung bestätigt. */
    @Test fun ruhetagErzwungenNurMitBestaetigtemHrvAlarm() {
        val six = (1..6).map { ride(it, 90.0, 0.75, 5400.0, mapOf(2 to 5000, 4 to 200)) }
        val ohne = LoadHistoryAnalyzer.analyze(six, 60.0, false, TODAY)
        val mit = LoadHistoryAnalyzer.analyze(six, 60.0, true, TODAY)
        assertTrue(ohne.restDayDue && !ohne.forceRest)
        assertTrue(mit.forceRest && !mit.restDayDue)
        /* Harter Vortag plus bestätigter Alarm bleibt ein erzwungener Ruhetag — auch ohne Serie. */
        assertTrue(LoadHistoryAnalyzer.analyze(listOf(intervals(1)), 60.0, true, TODAY).forceRest)
        assertTrue(!LoadHistoryAnalyzer.analyze(listOf(intervals(1)), 60.0, false, TODAY).forceRest)
    }

    /* Sechs wechselnde Belastungstage: Ruhetag fällig, aber nicht erzwungen — nur Deckel. */
    @Test fun sechsWechselndeTageDeckelnNur() {
        val loads = listOf(50.0, 95.0, 55.0, 100.0, 48.0, 85.0)
        val r = evaluate(loads.mapIndexed { i, l -> ride(i + 1, l, 0.65, l * 60, mapOf(1 to 1200, 2 to (l * 60).toInt() - 1200)) })
        assertEquals(6, r.loadHistory.consecutiveDays)
        assertTrue(r.loadHistory.restDayDue)
        assertVerdict("6 wechselnde Tage", Verdict.AMBER, r)
    }

    /* Lockere Tage verlängern die Serie nicht und unterbrechen sie nicht. Pendlerwoche:
       fünf kurze Fahrten, zwei Ausfahrten am Wochenende — keine Dauerserie, Ampel grün. */
    @Test fun lockereTageZaehlenNichtZurSerie() {
        val loads = listOf(35.0, 35.0, 35.0, 90.0, 110.0, 35.0, 35.0, 35.0, 35.0, 35.0)   // gestern … vor 10 Tagen
        val rides = loads.mapIndexed { i, l -> ride(i + 1, l, 0.62, l * 60, mapOf(1 to 900, 2 to (l * 60).toInt() - 900)) }
        val lh = LoadHistoryAnalyzer.analyze(rides, 60.0, false, TODAY)
        assertEquals(2, lh.consecutiveDays)
        assertTrue(!lh.restDayDue && !lh.forceRest)
        assertVerdict("Pendlerwoche", Verdict.GREEN, evaluate(rides))
        /* Ein echter Ruhetag beendet die Serie. */
        val mitPause = LoadHistoryAnalyzer.analyze(rides.filterNot { it.localDate == d(3) }, 60.0, false, TODAY)
        assertEquals(0, mitPause.consecutiveDays)
    }

    /* Tageslast aus der Wellness-Reihe: was intervals.icu nicht zur Fitness zählt (E-Bike,
       Krafttraining), macht aus einem Ruhetag keinen Trainingstag. */
    @Test fun tageslastAusDerWellnessReiheGehtVor() {
        val rides = (1..6).map { ride(it, 90.0, 0.70, 5400.0, mapOf(2 to 5000)) }
        val alle = LoadHistoryAnalyzer.analyze(rides, 60.0, false, TODAY)
        assertEquals(6, alle.consecutiveDays)
        val loads = (1..6).associate { d(it) to if (it == 3) 0.0 else 90.0 }
        val bereinigt = LoadHistoryAnalyzer.analyze(rides, 60.0, false, TODAY, dayLoads = loads)
        assertEquals(2, bereinigt.consecutiveDays)
        assertEquals(mapOf(d(1) to 12.0, d(2) to 90.0),
            DayLoads.byDate(listOf(WellnessDay(d(1), load = 12.0), WellnessDay(d(2))), listOf(ride(1, 80.0), ride(2, 90.0)), TODAY))
    }

    /* Für heute und die Folgetage trägt intervals.icu die Last GEPLANTER Einheiten ein (Prognose).
       Sie zählt nie als Tageslast — für heute gelten nur hochgeladene Einheiten. */
    @Test fun planlastVonHeuteZaehltNicht() {
        val w = listOf(WellnessDay(d(1), load = 11.0), WellnessDay(d(0), load = 40.0), WellnessDay(d(-2), load = 67.0))
        assertEquals(mapOf(d(1) to 11.0), DayLoads.byDate(w, emptyList(), TODAY))
        assertEquals(mapOf(d(1) to 11.0, d(0) to 30.0), DayLoads.byDate(w, listOf(ride(0, 30.0)), TODAY))
    }

    /* Eine lockere Einheit (30 min Rolle, Last 11) ist erledigt — auch unter der Mindestlast. Für die
       Belastungsregeln bleibt sie ein lockerer Tag; ein kurzer E-Bike-Weg zählt gar nicht. */
    @Test fun lockereEinheitIstErledigt() {
        val spin = ride(0, 11.0, 0.55, 1800.0, mapOf(1 to 1800), "VirtualRide")
        val lh = LoadHistoryAnalyzer.analyze(listOf(spin), 44.0, false, TODAY)
        assertTrue(lh.trainedToday)
        assertFalse(lh.hardToday)
        val ebike = ride(0, 3.0, 0.3, 1500.0, emptyMap(), "EBikeRide")
        assertFalse(LoadHistoryAnalyzer.analyze(listOf(ebike), 44.0, false, TODAY).trainedToday)
        val kurz = ride(0, 4.0, 0.5, 420.0, mapOf(1 to 420), "VirtualRide")
        assertFalse(LoadHistoryAnalyzer.analyze(listOf(kurz), 44.0, false, TODAY).trainedToday)
    }

    /* Foster-Monotonie über abgeschlossene Tage: eine heutige Einheit ändert sie nicht. */
    @Test fun monotonieOhneHeutigenTag() {
        val past = (1..6).map { ride(it, 60.0 + 10 * (it % 3)) }
        val morning = LoadHistoryAnalyzer.analyze(past, 60.0, false, TODAY)
        val evening = LoadHistoryAnalyzer.analyze(past + ride(0, 120.0), 60.0, false, TODAY)
        assertEquals(morning.monotony, evening.monotony, 1e-9)
    }

    /* Serientage stecken in ATL/Form; der Abzug zählt sie nicht noch einmal. */
    @Test fun serieOhneDoppelabzug() {
        val r = LoadHistoryAnalyzer.analyze((1..5).map { ride(it, 60.0 + 15 * (it % 2)) }, 60.0, false, TODAY)
        assertEquals(0, r.deduction)
    }

    /* Ein als Artefakt markierter HRV-Einbruch darf den zweiten Qualitätstag nicht blockieren (M3). */
    @Test fun artefaktBlockiertZweitenQualitaetstagNicht() {
        val wl = alternatingWellness().today { it.copy(hrv = hrvAtZ(-3.0)) }
        val cfg = AnalysisConfig(confounders = mapOf(d(0) to listOf("artifact")))
        assertVerdict("Artefakt nach hartem Tag", Verdict.GREEN, evaluate(listOf(intervals(1)), cfg, wl))
        assertVerdict("gleicher Tag ohne Markierung", Verdict.AMBER, evaluate(listOf(intervals(1)), wl = wl))
    }

    /* ACWR: EWMA, entkoppelt, ohne den heutigen Tag. Konstante Last → ≈ 1. */
    @Test fun acwrEwmaEntkoppelt() {
        val steady = (1..120).map { ride(it, 60.0) }
        val a = evaluate(steady).metrics.acwr!!
        assertEquals(1.0, a, 0.05)
        assertEquals(a, evaluate(steady + ride(0, 300.0)).metrics.acwr!!, 1e-9)
    }

    @Test fun heuteQualitaetsreizAbsolviert() = assertVerdict("Heute Qualität", Verdict.DONE,
        evaluate(listOf(ride(0, 72.0, 0.84, 3600.0, mapOf(4 to 1200), "VirtualRide", torqueWork = 1200))))
}
