package com.readiness.app

import com.readiness.app.data.AppJson
import com.readiness.app.data.Snapshot
import com.readiness.app.data.SnapshotMapper
import com.readiness.app.domain.CyclingVo2max
import com.readiness.app.domain.Vo2maxResult
import com.readiness.app.domain.Vo2maxRide
import com.readiness.app.domain.Vo2maxStatus
import com.readiness.app.repo.DemoData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Kachel und Detailansicht der Rad-VO2max: was bei vollem, altem und fehlendem Datenstand zu lesen ist. */
class Vo2maxSnapshotTest {

    private fun used(ago: Int, raw: Double, windows: Int = 40) =
        Vo2maxRide("${d(ago)}T09:00:00", Vo2maxStatus.USED, raw, windows, kg = 75.0, hrMax = 190.0)

    private fun result(rides: List<Vo2maxRide>, complete: Boolean = true, open: Int = 0): Vo2maxResult =
        CyclingVo2max.result(rides, complete, open)

    private fun view(r: Vo2maxResult, today: LocalDate = TODAY) = SnapshotMapper.vo2max(r, today)

    /** Jeden zweiten Tag eine Fahrt über vier Monate, zuletzt gestern; Rohwert steigt von 48 auf 54. */
    private val rising = (1..120 step 2).map { used(it, 54.0 - it / 20.0) }

    @Test fun kachelNenntWertTrendDatumUndGuete() {
        val v = view(result(rising))
        assertEquals("VO2max Rad (geschätzt)", v.tile.label)
        assertEquals("ml/kg/min", v.unit)
        assertTrue(v.tile.value, Regex("5\\d,\\d").matches(v.tile.value))
        assertEquals("↗ +1,2 in 28 Tagen · letzte verwertbare Fahrt 26.07.2026 · Güte gut", v.tile.sub)
        assertEquals("60 von 60 Fahrten der letzten 12 Monate gewertet", v.ridesNote)
        assertTrue(v.lines.any { it.contains("75,0 kg und HFmax 190") })
        assertEquals("neueste Fahrt zuerst", d(1), v.rides.first().date)
        assertEquals("ältester Stand zuerst", v.levels.map { it.date }.sorted(), v.levels.map { it.date })
        assertEquals("gut", v.rides.first().quality)
    }

    @Test fun kachelUndDiagrammZeigenDieselbeZahl() {
        for (i in 0 until 300) {
            val r = result((1..30).map { used(it, 50.0 + i * 0.0137) }); val v = view(r)
            val shown = { x: Double -> String.format(java.util.Locale.GERMANY, "%.1f", x) }
            assertEquals(v.tile.value, shown(v.levels.last().value))
            assertEquals("nicht zweimal gerundet", shown(r.levels.last().value), v.tile.value)
        }
    }

    @Test fun kleineAenderungIstKeinTrend() {
        val flat = view(result((1..120 step 2).map { used(it, 50.0) }))
        assertTrue(flat.tile.sub, flat.tile.sub.startsWith("→ ±0,0 in 28 Tagen"))
        assertTrue(flat.lines.first(), flat.lines.first().contains("üblichen Schwankung"))
        val falling = view(result((1..120 step 2).map { used(it, 48.0 + it / 20.0) }))
        assertTrue(falling.tile.sub, falling.tile.sub.startsWith("↘ -1,2 in 28 Tagen"))
        assertFalse(falling.lines.first(), falling.lines.first().contains("Schwankung"))
        // Pfeil und Erklärung folgen der gerundeten Zahl: 0,96 steht als 1,0 da und ist dann auch ein Anstieg
        val edge = view(result((1..120 step 2).map { used(it, 54.0 - it * 0.96 / 28 / CyclingVo2max.SLOPE) }))
        assertTrue(edge.tile.sub, edge.tile.sub.startsWith("↗ +1,0 in 28 Tagen"))
        assertFalse(edge.lines.first(), edge.lines.first().contains("Schwankung"))
    }

    /* „Reicht die Datenqualität nicht, bleibt der letzte Wert mit Altersangabe stehen.“ */
    @Test fun alterStandBleibtMitAltersangabeStehen() {
        val now = view(result(rising))
        val later = view(result(rising + Vo2maxRide("${TODAY.plusDays(50)}T09:00:00", Vo2maxStatus.NO_HR)), TODAY.plusDays(60))
        assertEquals(now.tile.value, later.tile.value)
        assertEquals("kein Trend ohne neue Fahrten in den letzten 28 Tagen · letzte verwertbare Fahrt 26.07.2026 (vor 61 Tagen) · Güte gering", later.tile.sub)
        assertTrue(later.lines.any { it.contains("gealtert") })
        assertEquals("nicht gewertet, aber sichtbar", "keine Herzfrequenz", later.rides.first().note)
        // auch nach mehr als einem Jahr ohne verwertbare Fahrt steht der letzte Wert noch da, nur die Liste ist leer
        val muchLater = view(result(rising), TODAY.plusDays(500))
        assertEquals(now.tile.value, muchLater.tile.value)
        assertTrue(muchLater.levels.isEmpty() && muchLater.rides.isEmpty())
    }

    @Test fun ersteFahrtNachLangerPauseAendertDenStandNochNicht() {
        val v = view(result(rising.map { it.copy(start = "${LocalDate.parse(it.date).minusDays(60)}T09:00:00") } + used(1, 40.0)))
        assertEquals(view(result(rising)).tile.value, v.tile.value)
        assertTrue(v.lines.joinToString(), v.lines.any { it.startsWith("Stand vom 27.05.2026") })
        assertTrue(v.tile.sub.contains("letzte verwertbare Fahrt 26.07.2026"))
    }

    @Test fun ohneWertSagtDieKachelWarum() {
        val fresh = view(result(emptyList(), complete = false))
        assertEquals("–", fresh.tile.value); assertEquals("", fresh.unit)
        assertEquals("wird aus deinen Radfahrten der letzten 12 Monate berechnet", fresh.tile.sub)
        assertTrue(view(result(emptyList(), complete = false, open = 1)).tile.sub.endsWith("berechnet · noch 1 Fahrt auszuwerten"))

        // der häufigste Grund steht auf der Kachel: fehlendes Gewicht lässt sich in intervals.icu nachtragen
        val none = view(result((1..5).map { Vo2maxRide("${d(it)}T09:00:00", if (it == 1) Vo2maxStatus.NO_POWER else Vo2maxStatus.NO_WEIGHT) }))
        assertEquals("–", none.tile.value)
        assertEquals("noch keine verwertbare Radfahrt, meistens: kein Gewicht in intervals.icu", none.tile.sub)
        assertEquals("keine Radfahrt in den letzten 12 Monaten", view(result(emptyList())).tile.sub)
        assertTrue(view(result(listOf(used(1, 50.0)))).tile.sub.contains("noch zu wenige verwertbare Fahrten"))
    }

    @Test fun waehrendDesNachladensStehtDerFortschrittDabei() {
        assertTrue(view(result(rising, complete = false, open = 42)).tile.sub.endsWith("noch 42 Fahrten auszuwerten"))
        assertTrue(view(result(rising, complete = false)).tile.sub.endsWith("Verlauf wird noch ergänzt"))
    }

    @Test fun jedeNichtGewerteteFahrtNenntDenGrund() {
        val v = view(result(rising + Vo2maxStatus.entries.filter { it != Vo2maxStatus.USED }.map { Vo2maxRide("${d(2)}T09:00:00", it) }))
        val not = v.rides.filter { it.value == null }
        assertEquals(Vo2maxStatus.entries.size - 1, not.size)
        assertEquals(not.size, not.map { it.note }.toSet().size)
        assertTrue(not.all { it.note.isNotBlank() && it.quality.isEmpty() })
        assertTrue(v.rides.filter { it.value != null }.all { it.note.isEmpty() && it.quality.isNotEmpty() })
        assertTrue(v.ridesNote, v.ridesNote.endsWith("1 über Strava importiert und deshalb nicht auswertbar"))
    }

    // ---------------------------------------------------------------- Prüfung der HFmax

    private fun withTop(top: Double?, complete: Boolean = true) =
        view(result(rising.map { it.copy(topHr = if (it.date == d(41)) top else 171.0) }, complete))

    @Test fun hoehererGemessenerPulsBittetUmPruefung() {
        val v = withTop(192.6)
        assertTrue(v.lines.joinToString(), v.lines.contains("HFmax prüfen: Am 16.06.2026 erreichte der Puls 193, hinterlegt sind 190. " +
            "Hat ein Brustgurt gemessen, gehört der höhere Wert in intervals.icu"))
        assertTrue("steht auch auf der Kachel", v.tile.sub.endsWith("Güte gut · HFmax prüfen"))
        assertEquals("gerechnet wird weiter mit der Angabe aus intervals.icu", view(result(rising)).tile.value, v.tile.value)
        assertTrue("schon während des ersten Durchgangs", withTop(192.6, complete = false).lines.any { it.startsWith("HFmax prüfen") })
    }

    @Test fun einSchlagUnterschiedIstKeinAnlass() {
        for ((top, text) in listOf(188.5 to "HFmax passt auf 1 Schlag", 190.0 to "HFmax passt", 191.4 to "HFmax passt auf 1 Schlag")) {
            val v = withTop(top)
            assertTrue(v.lines.joinToString(), v.lines.contains("$text: höchster Puls der letzten 12 Monate ${Math.round(top)} am 16.06.2026"))
            assertFalse(v.tile.sub.contains("HFmax"))
        }
        assertTrue(withTop(191.5).tile.sub.contains("HFmax prüfen"))
    }

    /* Wer die HFmax in intervals.icu ändert, liest überall die neue, nicht die, mit der einst ausgewertet wurde. */
    @Test fun geaenderteHfmaxStehtImTextUndInDerZahl() {
        val v = view(CyclingVo2max.result(rising, complete = true, open = 0, hrMax = 185.0))
        assertTrue(v.lines.joinToString(), v.lines.contains("Zuletzt gerechnet mit 75,0 kg und HFmax 185 aus intervals.icu"))
        assertTrue("fünf Schläge weniger: weniger als vorher", num(v.tile.value) < num(view(result(rising)).tile.value) - 1)
    }

    private fun num(s: String) = s.replace(',', '.').toDouble()

    @Test fun nieErreichteHfmaxWirdBenanntAberErstNachEinemGanzenJahr() {
        assertTrue(withTop(180.0).lines.contains("HFmax nicht erreicht: höchster Puls der letzten 12 Monate 180 am 16.06.2026"))
        assertFalse(withTop(180.0, complete = false).lines.any { it.startsWith("HFmax") })
        assertFalse("ohne belastbaren Puls keine Aussage", view(result(rising)).lines.any { it.startsWith("HFmax") })
        // ein höherer Puls von vor über einem Jahr zählt nicht mehr
        val old = Vo2maxRide("${d(400)}T09:00:00", Vo2maxStatus.USED, 50.0, 40, 75.0, 190.0, topHr = 197.0)
        assertTrue(view(result(rising.map { it.copy(topHr = 189.0) } + old)).lines.any { it.startsWith("HFmax passt auf 1 Schlag: höchster Puls der letzten 12 Monate 189") })
    }

    // ---------------------------------------------------------------- Zustandsscore und Update

    /* Ein Stand aus Version 4.4 kennt das Feld nicht: er muss lesbar bleiben, sonst wäre die App nach
       dem Update bis zum ersten Abruf leer. */
    @Test fun standVorDemUpdateBleibtLesbar() {
        val snap = SnapshotMapper.map(evaluate(), com.readiness.app.domain.AnalysisConfig()).copy(vo2max = view(result(rising)))
        val json = AppJson.encodeToString(Snapshot.serializer(), snap)
        assertEquals(snap, AppJson.decodeFromString(Snapshot.serializer(), json))
        val before = AppJson.encodeToString(Snapshot.serializer(), snap.copy(vo2max = null))
        assertFalse(before.contains("vo2max"))
        val read = AppJson.decodeFromString(Snapshot.serializer(), before)
        assertNull(read.vo2max)
        assertEquals(snap.score, read.score)
        assertEquals("die neue Kachel steht neben den vorhandenen, nicht in ihnen", snap.tiles, read.tiles)
    }

    @Test fun demoZeigtErfundeneWerteMitVollerAnsicht() {
        val rides = DemoData.vo2maxRides(TODAY)
        assertEquals("gleicher Tag, gleiche Werte", rides, DemoData.vo2maxRides(TODAY))
        val v = view(result(rides))
        assertNotNull(v.tile.value.replace(',', '.').toDoubleOrNull())
        assertTrue(v.levels.size > 100)
        assertTrue(v.rides.any { it.value == null } && v.rides.any { it.quality == "mittel" })
        assertTrue(rides.all { it.day < TODAY.toEpochDay() })
        assertTrue(v.lines.joinToString(), v.lines.any { it.startsWith("HFmax passt auf 1 Schlag: höchster Puls der letzten 12 Monate 187") })
    }
}
