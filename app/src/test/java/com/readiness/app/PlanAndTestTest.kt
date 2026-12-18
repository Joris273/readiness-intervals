package com.readiness.app

import com.readiness.app.data.AppJson
import com.readiness.app.data.EventDto
import com.readiness.app.domain.*
import com.readiness.app.repo.IcuMapper
import com.readiness.app.repo.IcuMapper.toDomain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A1 eFTP-Rückgang nur mit Maximalbeleg, A2 Puls bei gleicher Leistung, A3 Testhinweis,
 * B Hinweis zur geplanten Einheit.
 */
class PlanAndTestTest {

    private val flatWl = (119 downTo 0).map { WellnessDay(d(it), 57.0, 57.0, 44.0, 42.0, 23400.0, 71.0) }

    // ------------------------------------------------------------ A1

    /** Älteres Fenster mit einem echten Test (ungeplant, IF 1,00), danach nur Planeinheiten mit IF 0,86–0,88. */
    private fun planPhase(testPlanned: Boolean = false, raceNow: Boolean = false): Progression {
        val ss = mutableListOf<Session>()
        ss += ride(74, 51.0, 1.00, 1800.0, mapOf(4 to 600, 5 to 1200), eftp = 310.0).copy(planned = testPlanned)
        (70 downTo 0 step 3).forEach { i ->
            ss += ride(i, 75.0, 0.87, 3600.0, mapOf(2 to 1800, 4 to 1500), eftp = if (i < 42) 280.0 else 290.0)
                .copy(planned = true, race = raceNow && i == 10)
        }
        return ProgressionAnalyzer.analyze(flatWl, ss, AnalysisConfig(cycles = 1), TODAY)
    }

    @Test fun planeinheitenSindKeineMaximalversuche() {
        val p = planPhase()
        assertTrue("eFTP-Rückgang verworfen", p.eftpSuppressedNoAttempt)
        assertNull(p.eftpDeltaPct)
        assertFalse(Marker.EFTP in p.decliners)
        assertEquals(74, p.daysSinceTest)
    }

    @Test fun rennenZaehltAuchMitPlan() {
        val p = planPhase(raceNow = true)
        assertFalse(p.eftpSuppressedNoAttempt)
        assertEquals(10, p.daysSinceTest)
    }

    @Test fun ungeplanteHarteEinheitBleibtVersuch() {
        val s = ride(3, 90.0, 0.90, 3600.0, mapOf(4 to 2400))
        assertTrue(EffortQuality.canSetEftp(s, null))
        assertFalse(EffortQuality.canSetEftp(s.copy(planned = true), null))
        assertTrue(EffortQuality.canSetEftp(s.copy(planned = true, race = true), null))
    }

    // ------------------------------------------------------------ A2

    @Test fun gleichmaessigeBloeckeAusDemStream() {
        // 5 min locker 120 W, 10 min 190 W (Puls steigt von 110 auf 130 und bleibt), 5 min 120 W
        val w = List(300) { 120.0 } + List(600) { 190.0 } + List(300) { 120.0 }
        val hr = List(300) { 105.0 } + List(600) { i -> if (i < 120) 110.0 + i / 6.0 else 130.0 } + List(300) { 112.0 }
        val s = Streams.normalize(w, List(1200) { 90.0 }, hr, null)!!
        val b = Streams.steadyBlocks(s)
        val main = b.firstOrNull { it.watts in 185..195 }
        assertNotNull("10-min-Block gefunden: $b", main)
        assertTrue("Dauer ${main!!.seconds}", main.seconds in 560..640)
        assertEquals(130.0, main.hr.toDouble(), 1.5)
    }

    private fun hrpScen(hrPrev: Int, hrNow: Int): Progression {
        val ss = (83 downTo 0 step 3).map { i ->
            val h = (if (i < 42) hrNow else hrPrev) + (i % 2)   // ±1 bpm Tagesrauschen
            val tq = TorqueMetrics(blocks = listOf(SteadyBlock(190, h, 600, 5), SteadyBlock(190, h + 1, 600, 20), SteadyBlock(150, h - 12, 900, 40)))
            ride(i, 60.0, 0.65, 3600.0, mapOf(1 to 600, 2 to 3000), tq = tq, trainer = true).copy(planned = true)
        }
        return ProgressionAnalyzer.analyze(flatWl, ss, AnalysisConfig(cycles = 1), TODAY)
    }

    @Test fun pulsBeiGleicherLeistungSinkt() {
        val p = hrpScen(130, 125)
        val h = p.hrAtPower!!
        assertTrue(h.indoor)
        assertEquals(-5.0, h.deltaBpm, 1.0)
        assertTrue("besser: ${h.deltaPct} > Band ${h.band}", h.deltaPct > h.band)
        assertTrue(Marker.HR_AT_POWER in p.drivers)
    }

    @Test fun pulsBeiGleicherLeistungUnveraendert() {
        val h = hrpScen(130, 130).hrAtPower!!
        assertTrue("im Rauschband: ${h.deltaPct} / ${h.band}", kotlin.math.abs(h.deltaPct) <= h.band)
    }

    @Test fun ohneVergleichbareBloeckeKeinMarker() {
        val ss = (83 downTo 0 step 3).map { i ->
            val w = if (i < 42) 230 else 170   // andere Leistung je Fenster
            ride(i, 60.0, 0.65, 3600.0, tq = TorqueMetrics(blocks = listOf(SteadyBlock(w, 130, 600, 5))))
        }
        assertNull(ProgressionAnalyzer.analyze(flatWl, ss, AnalysisConfig(cycles = 1), TODAY).hrAtPower)
    }

    // ------------------------------------------------------------ B

    private fun plan(z: Map<Int, Int>, load: Double = 60.0, sec: Double = 3600.0, torque: Int = 0, done: Boolean = false, ago: Int = 0) =
        PlannedWorkout(d(ago), "Plan", "Ride", load, sec, 0.8, z, torque, done)

    private val easy = plan(mapOf(1 to 500, 2 to 3100), load = 40.0)
    private val threshold = plan(mapOf(1 to 645, 2 to 1320, 4 to 1635), load = 67.0, torque = 1620)
    private val vo2 = plan(mapOf(1 to 1200, 2 to 1500, 5 to 900), load = 75.0)
    private val long = plan(mapOf(1 to 1800, 2 to 9000), load = 130.0, sec = 10800.0)

    @Test fun einordnungWieGefahreneEinheiten() {
        assertEquals(StimulusType.NONE, PlanAdvisor.classify(easy, 57.0).stimulus)
        val t = PlanAdvisor.classify(threshold, 57.0)
        assertEquals(StimulusType.THRESHOLD, t.stimulus); assertTrue(t.torque); assertTrue(t.quality)
        assertEquals(StimulusType.VO2MAX, PlanAdvisor.classify(vo2, 57.0).stimulus)
        assertEquals(StimulusType.VOLUME, PlanAdvisor.classify(long, 57.0).stimulus)
    }

    private fun lh(hardY: Boolean = false, yType: StimulusType = StimulusType.NONE, bigY: Boolean = false) =
        LoadHistoryAnalyzer.analyze(emptyList(), 57.0, false, TODAY).copy(hardYesterday = hardY, yesterdayType = yType, bigYesterday = bigY)

    private fun fit(p: PlannedWorkout, morning: Verdict, l: LoadHistory = lh()) =
        PlanAdvisor.advise(p, Recommendation(morning, morning), l, 57.0)!!

    @Test fun qualitaetNurAnGruenenTagen() {
        assertEquals(PlanFit.FITS, fit(threshold, Verdict.GREEN).fit)
        fit(threshold, Verdict.AMBER).let {
            assertEquals(PlanFit.NOT_ADVISED, it.fit); assertEquals(PlanAlternative.EASY_SAME_DURATION, it.alternative)
        }
        assertEquals(PlanFit.NOT_ADVISED, fit(vo2, Verdict.RED).fit)
        assertEquals(PlanFit.ADAPT, fit(vo2, Verdict.UNKNOWN).fit)
    }

    @Test fun lockerPasstAuchAnGelbenTagen() {
        assertEquals(PlanFit.FITS, fit(easy, Verdict.AMBER).fit)
        assertEquals(PlanFit.ADAPT, fit(easy, Verdict.RED).fit)
    }

    @Test fun gleicherReizWieGesternErgaenzen() {
        val a = fit(vo2, Verdict.GREEN, lh(hardY = true, yType = StimulusType.VO2MAX))
        assertEquals(PlanFit.ADAPT, a.fit); assertEquals(StimulusType.THRESHOLD, a.complement)
        assertEquals(PlanFit.FITS, fit(threshold, Verdict.GREEN, lh(hardY = true, yType = StimulusType.VO2MAX)).fit)
    }

    @Test fun langerUmfang() {
        assertEquals(PlanFit.ADAPT, fit(long, Verdict.AMBER).fit)
        assertEquals(PlanFit.ADAPT, fit(long, Verdict.GREEN, lh(bigY = true)).fit)
        assertEquals(PlanFit.FITS, fit(long, Verdict.GREEN).fit)
    }

    @Test fun erledigteEinheit() = assertEquals(PlanFit.DONE, fit(threshold.copy(done = true), Verdict.AMBER).fit)

    @Test fun planImGesamtergebnis() {
        val r = evaluate(wl = wellnessSeries()).let {
            ReadinessEngine.evaluate(wellnessSeries(), emptyList(), THRESHOLDS, AnalysisConfig(), TODAY,
                planned = listOf(threshold, plan(mapOf(2 to 3600), ago = 1), plan(mapOf(4 to 2400), load = 70.0, ago = -1)))
        }
        assertNotNull(r.plan)
        assertEquals(threshold, r.plan!!.workout)
        assertEquals(70.0, r.planTomorrow!!.load, 1e-9)
    }

    /** Kalendereintrag im Format der API (Feldauswahl aus einem echten Abruf, ohne Freitext). */
    @Test fun kalendereintragLesen() {
        val json = """{"category":"WORKOUT","type":"Ride","name":"Schwelle","start_date_local":"${d(0)}T00:00:00",
            "icu_training_load":67,"icu_intensity":81.5,"moving_time":3600,"paired_activity_id":null,
            "workout_doc":{"zoneTimes":[{"id":"Z1","secs":645,"zone":1},{"id":"Z2","secs":1320,"zone":2},
              {"id":"Z4","secs":1635,"zone":4},{"id":"SS","secs":1620,"zone":8,"gap":true}],
             "steps":[{"duration":480,"power":{"start":45,"end":65,"units":"%ftp"},"cadence":{"value":90,"units":"rpm"}},
               {"duration":1980,"reps":3,"steps":[{"duration":540,"power":{"value":95,"units":"%ftp"},"cadence":{"value":65,"units":"rpm"}},
               {"duration":120,"power":{"value":65,"units":"%ftp"},"cadence":{"value":85,"units":"rpm"}}]}]}}"""
        val w = AppJson.decodeFromString(EventDto.serializer(), json).toDomain()!!
        assertEquals(1635, w.zoneSeconds[4])
        assertNull("Sweet-Spot-Band ist keine Zone", w.zoneSeconds[8])
        assertEquals(1620, w.torqueSec)
        assertFalse(w.done)
        assertEquals(0.815, w.intensity!!, 1e-9)
    }

    // ------------------------------------------------------------ A3

    /** Nur Planeinheiten seit 80 Tagen, heute grün: Testhinweis. */
    private fun planOnly(extra: List<Session> = emptyList(), planned: List<PlannedWorkout> = emptyList()) =
        ReadinessEngine.evaluate(wellnessSeries(), (80 downTo 2 step 4).map {
            ride(it, 60.0, 0.75, 3600.0, mapOf(2 to 2400, 3 to 1200)).copy(planned = true)
        } + extra, THRESHOLDS, AnalysisConfig(), TODAY, planned = planned)

    private fun hasTestNote(r: ReadinessResult) = r.recommendation.notes.any { it.code == NoteCode.TEST_DUE }

    @Test fun testhinweisNachLangerZeitOhneTest() {
        val r = planOnly()
        assertEquals(Verdict.GREEN, r.recommendation.morning)
        assertTrue(hasTestNote(r))
    }

    @Test fun keinTesthinweisNachKuerzlichemTest() =
        assertFalse(hasTestNote(planOnly(listOf(ride(10, 51.0, 1.0, 1800.0, mapOf(4 to 600, 5 to 1200))))))

    @Test fun keinTesthinweisAnLockeremPlantag() {
        assertFalse(hasTestNote(planOnly(planned = listOf(easy))))
        assertTrue(hasTestNote(planOnly(planned = listOf(threshold))))
    }
}
