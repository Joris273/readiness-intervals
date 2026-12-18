package com.readiness.app

import com.readiness.app.data.SecurePrefs
import com.readiness.app.data.SubjectiveOverlay
import com.readiness.app.data.SubjectiveRecord
import com.readiness.app.data.WellnessDto
import com.readiness.app.domain.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Befinden: Eintrag, Abgleich mit intervals.icu, Beschwerden-Regel, Verlauf mit Auffälligkeiten. */
class WellbeingTest {

    // ------------------------------------------------------------ Abgleich

    private val rec = SubjectiveRecord(fatigue = 3, soreness = 2, stress = 3, mood = 2, motivation = 2, injury = 1)

    @Test fun ausstehenderEintragGiltSofort() {
        val w = listOf(WellnessDto(id = d(0), hrv = 40.0))
        val out = SubjectiveOverlay.apply(w, mapOf(d(0) to rec))
        assertEquals(3.0, out.single().fatigue!!, 0.0)
        assertEquals("Uhrenwerte bleiben", 40.0, out.single().hrv!!, 0.0)
    }

    @Test fun serverHatDasLetzteWortNachDerUebertragung() {
        val w = listOf(WellnessDto(id = d(0), fatigue = 1.0, soreness = 1.0, stress = 1.0, mood = 1.0, motivation = 1.0))
        assertEquals(1.0, SubjectiveOverlay.apply(w, mapOf(d(0) to rec.copy(synced = true))).single().fatigue!!, 0.0)
        // noch nicht übertragen: der lokale, neuere Eintrag gilt
        assertEquals(3.0, SubjectiveOverlay.apply(w, mapOf(d(0) to rec)).single().fatigue!!, 0.0)
    }

    @Test fun fehlendeZeileWirdAngelegt() {
        val out = SubjectiveOverlay.apply(listOf(WellnessDto(id = d(1))), mapOf(d(0) to rec.copy(synced = true)))
        assertEquals(listOf(d(1), d(0)), out.map { it.id })
        assertEquals(1.0, out.last().injury!!, 0.0)
    }

    @Test fun nurSubjektiveFelderWerdenGeschrieben() =
        assertEquals(setOf("fatigue", "soreness", "stress", "mood", "motivation", "injury"), rec.fields().keys)

    @Test fun uhrzeitEingabe() {
        assertEquals(9 to 30, SecurePrefs.parseTime("09:30"))
        assertEquals(7 to 5, SecurePrefs.parseTime(" 7.05 "))
        assertNull(SecurePrefs.parseTime("24:00"))
        assertNull(SecurePrefs.parseTime("9"))
        assertNull(SecurePrefs.parseTime("09:7"))
    }

    // ------------------------------------------------------------ Bewertung

    private fun entry(f: Int, s: Int, st: Int, m: Int, mo: Int, inj: Int = 1) =
        SubjectiveEntry(soreness = s.toDouble(), fatigue = f.toDouble(), stress = st.toDouble(),
            mood = m.toDouble(), motivation = mo.toDouble(), injury = inj.toDouble())

    @Test fun beschwerdenNehmenDasGrueneLicht() {
        val ok = evaluate(wl = wellnessSeries().today { it.copy(subjective = entry(1, 1, 1, 1, 1, inj = 2)) })
        assertEquals(Verdict.GREEN, ok.recommendation.verdict)
        val r = evaluate(wl = wellnessSeries().today { it.copy(subjective = entry(1, 1, 1, 1, 1, inj = 3)) })
        assertEquals(Verdict.AMBER, r.recommendation.verdict)
        assertTrue(r.recommendation.notes.any { it.code == NoteCode.INJURY_REPORTED })
    }

    /* Am Gerät gesehen: „zweiter Qualitätstag vertretbar" stand neben „heute keine Intensität". */
    @Test fun keinWiderspruchNachSpaeteremDeckel() {
        val gruen = evaluate(listOf(intervals(1)), wl = wellnessSeries())
        assertTrue("Ausgangslage: Hinweis auf zweiten Qualitätstag", gruen.recommendation.notes.any { it.code == NoteCode.SECOND_QUALITY_DAY })
        val r = evaluate(listOf(intervals(1)), wl = wellnessSeries().today { it.copy(subjective = entry(1, 1, 1, 1, 1, inj = 3)) })
        assertFalse(r.recommendation.notes.any { it.code == NoteCode.SECOND_QUALITY_DAY })
    }

    @Test fun beschwerdenZaehlenNichtImBefindensIndex() {
        val r = evaluate(wl = wellnessSeries().today { it.copy(subjective = entry(1, 1, 1, 1, 1, inj = 4)) })
        assertEquals(0.0, r.metrics.subjectiveIndex!!, 1e-9)
    }

    // ------------------------------------------------------------ Verlauf

    /** 60 Tage Einträge; [week] überschreibt die letzten Tage (Index 0 = heute). */
    private fun history(base: SubjectiveEntry, recent: List<SubjectiveEntry> = emptyList(), ctl: Double = 57.0, atl: Double = 55.0) =
        (59 downTo 0).map { ago -> WellnessDay(d(ago), ctl, atl, 44.0, 42.0, 23400.0, 71.0, subjective = recent.getOrNull(ago) ?: base) }

    private fun codes(t: SubjectiveTrend) = t.findings.map { it.code to it.item }

    @Test fun ruhigerVerlaufOhneBefund() {
        val t = SubjectiveTrends.analyze(history(entry(2, 2, 2, 2, 2)), TODAY, -5.0)
        assertTrue(t.findings.isEmpty())
        assertEquals(28, t.grid.getValue(SubjectiveItem.FATIGUE).size)
        assertEquals(28, t.entries28)
    }

    @Test fun anhaltendHoherStress() {
        val wk = List(7) { i -> if (i < 5) entry(2, 2, 3, 2, 2) else entry(2, 2, 2, 2, 2) }
        val t = SubjectiveTrends.analyze(history(entry(2, 2, 2, 2, 2), wk), TODAY, -5.0)
        assertTrue(codes(t).toString(), SubjectiveFindingCode.PERSISTENT to SubjectiveItem.STRESS in codes(t))
    }

    @Test fun ueberZweiWochenMuedeMitUeberlastungshinweis() {
        val two = List(14) { i -> if (i < 11) entry(3, 2, 2, 2, 2) else entry(2, 2, 2, 2, 2) }
        val t = SubjectiveTrends.analyze(history(entry(2, 2, 2, 2, 2), two), TODAY, -10.0)
        assertTrue(codes(t).toString(), SubjectiveFindingCode.LONG_TERM to SubjectiveItem.FATIGUE in codes(t))
    }

    @Test fun schlechterAlsUeblich() {
        // üblich „frisch“ (1), diese Woche meist „normal“ (2): keine hohe Stufe, aber deutlich über der eigenen Basis
        val wk = List(7) { entry(2, 1, 1, 1, 1) }
        val t = SubjectiveTrends.analyze(history(entry(1, 1, 1, 1, 1), wk), TODAY, -5.0)
        val f = t.findings.first { it.code == SubjectiveFindingCode.ABOVE_USUAL }
        assertEquals(SubjectiveItem.FATIGUE, f.item)
        assertEquals(2.0, f.weekMean!!, 1e-9); assertEquals(1.0, f.baseMean!!, 1e-9)
    }

    @Test fun kombinationenStehenVorn() {
        val wk = List(7) { entry(3, 2, 3, 3, 3) }
        val t = SubjectiveTrends.analyze(history(entry(2, 2, 2, 2, 2), wk), TODAY, 5.0)
        val c = t.findings.take(3).map { it.code }
        assertEquals(listOf(SubjectiveFindingCode.MOOD_AND_MOTIVATION, SubjectiveFindingCode.STRESS_AND_FATIGUE,
            SubjectiveFindingCode.FATIGUE_WITHOUT_LOAD), c)
        // mit negativer Form ist die Müdigkeit durch das Training erklärt
        assertFalse(SubjectiveTrends.analyze(history(entry(2, 2, 2, 2, 2), wk), TODAY, -15.0).findings
            .any { it.code == SubjectiveFindingCode.FATIGUE_WITHOUT_LOAD })
    }

    @Test fun anhaltendeBeschwerden() {
        val wk = List(4) { i -> if (i < 3) entry(2, 2, 2, 2, 2, inj = 2) else entry(2, 2, 2, 2, 2) }
        val t = SubjectiveTrends.analyze(history(entry(2, 2, 2, 2, 2), wk), TODAY, -5.0)
        assertEquals(3, t.findings.first { it.code == SubjectiveFindingCode.INJURY_ONGOING }.highDays)
    }

    @Test fun ohneEintraegeNichts() {
        val wl = (30 downTo 0).map { WellnessDay(d(it), 57.0, 55.0, 44.0) }
        val t = SubjectiveTrends.analyze(wl, TODAY, 0.0)
        assertTrue(t.findings.isEmpty()); assertEquals(0, t.entries28)
    }
}
