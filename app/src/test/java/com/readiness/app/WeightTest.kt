package com.readiness.app

import com.readiness.app.data.SnapshotMapper
import com.readiness.app.data.WellnessDto
import com.readiness.app.domain.AnalysisConfig
import com.readiness.app.domain.BodyWeight
import com.readiness.app.domain.NoteCode
import com.readiness.app.domain.WellnessDay
import com.readiness.app.repo.IcuMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Körpergewicht: Kontext und relative Leistung — ohne jede Wirkung auf Score und Ampel.
 */
class WeightTest {

    /** Reihe mit Gewicht: `kg(back)` liefert den Wert des Tages oder null für „nicht gewogen". */
    private fun withWeight(base: List<WellnessDay> = wellnessSeries(), kg: (back: Int) -> Double?): List<WellnessDay> =
        base.mapIndexed { i, w ->
            val v = kg(base.size - 1 - i)
            w.copy(weight = v, weighed = v != null)
        }

    // ---- echte Wiegetage ----

    /* Die Waagen-Synchronisation schreibt den Vortageswert fort. Gewogen ist ein Tag nur mit
       Körperfett-Wert oder mit einem anderen Gewicht als am Vortag. */
    @Test fun aufgefuellteTageSindKeineMessung() {
        val dto = listOf(
            WellnessDto(id = d(4), weight = 70.0, bodyFat = 13.0),
            WellnessDto(id = d(3), weight = 70.0),                    // fortgeschrieben
            WellnessDto(id = d(2), weight = 70.0),                    // fortgeschrieben
            WellnessDto(id = d(1), weight = 69.4),                    // anderer Wert: gewogen
            WellnessDto(id = d(0), weight = 69.4, bodyFat = 12.8),    // gleicher Wert, aber mit Körperfett
        )
        val days = IcuMapper.map(dto, emptyList(), today = TODAY).wellness
        assertEquals(listOf(true, false, false, true, true), days.map { it.weighed })
    }

    @Test fun ohneGewichtKeinStatus() {
        assertNull(evaluate().metrics.weight)
        // nur fortgeschriebene Werte: ebenfalls keine Aussage
        val carried = wellnessSeries().map { it.copy(weight = 70.0, weighed = false) }
        assertNull(evaluate(wl = carried).metrics.weight)
    }

    @Test fun zuAlteMessungZaehltNicht() {
        assertNull(BodyWeight.analyze(withWeight { if (it == 45) 70.0 else null }, TODAY))
        assertNotNull(BodyWeight.analyze(withWeight { if (it == 10) 70.0 else null }, TODAY))
    }

    // ---- Trend ----

    @Test fun trendAusBekannterSteigung() {
        // 0,5 kg Verlust je Woche, jeden zweiten Tag gewogen
        val w = BodyWeight.analyze(withWeight { if (it % 2 == 0) 70.0 + it * 0.5 / 7 else null }, TODAY)!!
        assertEquals(-0.5, w.trendKgPerWeek!!, 1e-6)
        assertEquals(-0.5 / 70.5 * 100, w.trendPctPerWeek!!, 0.01)
        assertTrue(w.fastLoss)                                        // 0,71 % je Woche
        assertEquals(70.0, w.latestKg, 1e-9)
        assertEquals(0, w.ageDays)
    }

    @Test fun langsamerVerlustIstKeinBefund() {
        val w = BodyWeight.analyze(withWeight { 70.0 + it * 0.2 / 7 }, TODAY)!!
        assertEquals(-0.2, w.trendKgPerWeek!!, 1e-6)
        assertFalse(w.fastLoss)
    }

    /* Unverändertes Gewicht, selten gewogen, übliche Streuung: aus wenigen Punkten ergibt sich
       leicht eine scheinbar steile Gerade — sie darf nicht als schneller Verlust gelten. */
    @Test fun streuungOhneTrendIstKeinSchnellerVerlust() {
        val runs = 500
        val hits = (1..runs).count { seed ->
            val n = Noise(seed)
            BodyWeight.analyze(withWeight { if (it % 3 == 0) n.normal(70.0, 0.4) else null }, TODAY)!!.fastLoss
        }
        println("Gewicht: Fehlhinweis „schneller Verlust“ bei reinem Rauschen ${"%.1f".format(hits * 100.0 / runs)} %")
        assertTrue("Fehlhinweise: $hits von $runs", hits < runs * 0.02)
    }

    @Test fun zuWenigeWiegetageKeinTrend() {
        val w = BodyWeight.analyze(withWeight { if (it in listOf(0, 9, 20)) 70.0 else null }, TODAY)!!
        assertNull(w.trendKgPerWeek)
        assertFalse(w.fastLoss)
    }

    // ---- akuter Abfall ----

    @Test fun akuterAbfallNurMitHeutigerMessung() {
        val stable: (Int) -> Double = { 70.0 + if (it % 2 == 0) 0.2 else -0.2 }
        val drop = BodyWeight.analyze(withWeight { if (it == 0) 68.6 else stable(it) }, TODAY)!!
        assertTrue("Abfall ${drop.acuteDropKg} kg, SD ${drop.dailySd}", drop.acuteDrop)
        assertEquals(1.4, drop.acuteDropKg!!, 0.05)
        // derselbe Wert von gestern, heute nicht gewogen: kein Befund über heute
        val yesterday = BodyWeight.analyze(withWeight { when (it) { 0 -> null; 1 -> 68.6; else -> stable(it) } }, TODAY)!!
        assertFalse(yesterday.acuteDrop)
        assertEquals(1, yesterday.ageDays)
    }

    /* Beide Schwellen müssen reißen: 0,5 kg sind bei 70 kg unter 1 %, auch wenn die eigene
       Streuung sehr klein ist. */
    @Test fun kleineAbweichungIstKeinBefund() {
        val w = BodyWeight.analyze(withWeight { if (it == 0) 69.5 else 70.0 }, TODAY)!!
        assertFalse(w.acuteDrop)
    }

    /* Übliche Tagesschwankung (SD 0,4 kg) darf den Hinweis nur selten auslösen. */
    @Test fun rauschenLoestSeltenAus() {
        val runs = 500
        val hits = (1..runs).count { seed ->
            val n = Noise(seed)
            BodyWeight.analyze(withWeight { n.normal(70.0, 0.4) }, TODAY)!!.acuteDrop
        }
        println("Gewicht: Fehlhinweis „akuter Abfall“ bei reinem Rauschen ${"%.1f".format(hits * 100.0 / runs)} %")
        assertTrue("Fehlhinweise: $hits von $runs", hits < runs * 0.05)
    }

    // ---- keine Wirkung auf Score und Ampel ----

    @Test fun gewichtAendertWederScoreNochAmpel() {
        val base = evaluate()
        val heavyDrop = evaluate(wl = withWeight { if (it == 0) 67.5 else 70.0 + if (it % 2 == 0) 0.2 else -0.2 })
        val fastLoss = evaluate(wl = withWeight { 70.0 + it * 0.8 / 7 })
        for (r in listOf(heavyDrop, fastLoss)) {
            assertEquals(base.score, r.score)
            assertEquals(base.baseScore, r.baseScore)
            assertEquals(base.recommendation.verdict, r.recommendation.verdict)
        }
        assertTrue(heavyDrop.recommendation.notes.any { it.code == NoteCode.WEIGHT_ACUTE_DROP })
        assertTrue(fastLoss.progression.weightLossFast)
    }

    // ---- Anzeige ----

    @Test fun snapshotZeigtGewichtUndWattJeKilo() {
        val r = evaluate(wl = withWeight { if (it % 2 == 0) 70.0 else null })
        val s = SnapshotMapper.map(r, AnalysisConfig())
        assertEquals(295 / 70.0, s.thresholds.ftpPerKg!!, 1e-9)
        assertEquals(90, s.weight.size)
        assertEquals(45, s.weight.count { it.kg != null })
        assertTrue(s.weight.all { it.mean7 != null })
        val tile = s.tiles.first { it.label == "Gewicht" }
        assertEquals("70,0 kg", tile.value)
        assertFalse(tile.sub.contains("null"))
        // ohne Gewicht: keine Kachel, keine Reihe, keine W/kg
        val plain = SnapshotMapper.map(evaluate(), AnalysisConfig())
        assertTrue(plain.weight.isEmpty() && plain.tiles.none { it.label == "Gewicht" } && plain.thresholds.ftpPerKg == null)
    }

    @Test fun hinweiseHabenText() {
        val drop = SnapshotMapper.map(
            evaluate(wl = withWeight { if (it == 0) 67.5 else 70.0 + if (it % 2 == 0) 0.2 else -0.2 }), AnalysisConfig())
        assertTrue(drop.recoText, drop.recoText.contains("Flüssigkeit"))
        assertFalse(drop.recoText.contains("null"))
        val loss = SnapshotMapper.map(evaluate(wl = withWeight { 70.0 + it * 0.8 / 7 }), AnalysisConfig())
        assertTrue(loss.progression!!.text, loss.progression!!.text.contains("kg je Woche"))
    }
}
