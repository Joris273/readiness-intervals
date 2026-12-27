package com.readiness.app

import com.readiness.app.domain.CyclingVo2max
import com.readiness.app.domain.CyclingVo2max.Level
import com.readiness.app.domain.CyclingVo2max.Point
import com.readiness.app.domain.CyclingVo2max.Quality
import com.readiness.app.domain.Vo2maxRide
import com.readiness.app.domain.Vo2maxStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.random.Random

/** Sekundenwerte einer erfundenen Fahrt; auch von den Tests des Abrufs genutzt. */
class FakeRide {
    val time = ArrayList<Double?>(); val watts = ArrayList<Double?>(); val hr = ArrayList<Double?>()
    private var t = 0.0

    fun ride(seconds: Int, w: Double?, h: Double?, every: Int = 1) = apply {
        for (i in 0 until seconds step every) { time += t; watts += w; hr += h; t += every }
    }
    fun ride(seconds: Int, h: Double, w: (Int) -> Double) = apply {
        for (i in 0 until seconds) { time += t; watts += w(i); hr += h; t += 1.0 }
    }
    /** Aufzeichnung angehalten: die Zeit läuft weiter, Werte gibt es keine. */
    fun pause(seconds: Int) = apply { t += seconds }

    fun estimate(hrMax: Double = 190.0, kg: Double = 75.0) = CyclingVo2max.estimate(time, watts, hr, hrMax, kg)
    fun streams(): Map<String, List<Double?>> = mapOf("time" to time, "watts" to watts, "heartrate" to hr)
}

/**
 * Rechenkern der Rad-VO2max an erfundenen Fahrten, deren Ergebnis sich von Hand nachrechnen lässt.
 * Die Gegenprobe gegen die Python-Fassung an echten Fahrten steht in [Vo2maxParityTest].
 */
class CyclingVo2maxTest {

    /** Rohwert aus einem einzelnen Punkt: Gerade vom Ruhepunkt (45 | 3,5) durch (HF | VO2) bis HFmax. */
    private fun onePoint(w: Double, h: Double, hrMax: Double = 190.0, kg: Double = 75.0) =
        3.5 + ((12.35 * w + 300) / kg - 3.5) / (h - 45) * (hrMax - 45)

    // ---------------------------------------------------------------- je Fahrt

    @Test fun gleichmaessigeFahrtEntsprichtDerFormel() {
        val e = FakeRide().ride(3600, 200.0, 140.0).estimate()!!
        assertEquals(54.53, onePoint(200.0, 140.0), 0.01)      // von Hand: 36,93 ml/kg/min bei 140/min
        assertEquals(onePoint(200.0, 140.0), e.raw, 1e-9)
        assertEquals((3600 - 180 - 180) / 15 + 1, e.windows)
        assertEquals(140.0 / 190.0, e.hrShare, 1e-9)
    }

    @Test fun zweiStufenErgebenDieAusgleichsgerade() {
        // Die Pause trennt die Stufen: kein Fenster mischt beide. 57 Fenster bei 135/min, 69 bei 160/min
        val e = FakeRide().ride(1200, 180.0, 135.0).pause(60).ride(1200, 240.0, 160.0).estimate()!!
        assertEquals(57 + 69, e.windows)
        val x1 = 135.0 - 45; val y1 = (12.35 * 180 + 300) / 75 - 3.5
        val x2 = 160.0 - 45; val y2 = (12.35 * 240 + 300) / 75 - 3.5
        val slope = (57 * x1 * y1 + 69 * x2 * y2) / (57 * x1 * x1 + 69 * x2 * x2)
        assertEquals(3.5 + slope * (190 - 45), e.raw, 1e-9)
    }

    @Test fun derFahrtbeginnZaehltNicht() {
        assertNull(FakeRide().ride(359, 200.0, 140.0).estimate())
        assertEquals(1, FakeRide().ride(360, 200.0, 140.0).estimate()!!.windows)
        // eine viel zu hohe Leistung in den ersten drei Minuten ändert den Wert nicht
        val e = FakeRide().ride(180, 400.0, 110.0).ride(900, 200.0, 140.0).estimate()!!
        assertEquals(onePoint(200.0, 140.0), e.raw, 1e-9)
    }

    /* Der Pseudocode der Analyse löschte Zeilen vor der Fensterbildung: dann reicht ein Fenster über die
       Pause hinweg, und erholte Minuten zählen als Belastung. */
    @Test fun keinFensterLaeuftUeberEinePause() {
        val f = FakeRide().ride(180, 200.0, 140.0)
        repeat(20) { f.pause(60).ride(170, 200.0, 140.0) }     // 57 Minuten gleichmäßig, aber nie 180 s am Stück
        assertNull(f.estimate())
        val g = FakeRide().ride(180, 200.0, 140.0).pause(600).ride(600, 200.0, 140.0)
        assertEquals((600 - 180) / 15 + 1, g.estimate()!!.windows)
    }

    @Test fun kurzeAufzeichnungsluckenWerdenUeberbruecktLangeNicht() {
        val every4 = FakeRide().ride(1200, 200.0, 140.0, every = 4).estimate()!!
        assertEquals(onePoint(200.0, 140.0), every4.raw, 1e-9)
        assertNotNull(FakeRide().ride(1200, 200.0, 140.0, every = 5).estimate())
        assertNull(FakeRide().ride(1200, 200.0, 140.0, every = 6).estimate())
    }

    @Test fun rollphasenZaehlenNicht() {
        val f = FakeRide().ride(300, 200.0, 140.0)
        repeat(20) { f.ride(90, 260.0, 145.0).ride(40, 0.0, 135.0) }
        // nur die gleichmäßigen fünf Minuten am Anfang bleiben zu kurz: 300 s sind weniger als 180 + 180
        assertNull(f.estimate())
        // reines Rollen mit hohem Puls (Abfahrt nach dem Anstieg): unter der Mindestleistung
        assertNull(FakeRide().ride(1200, 30.0, 150.0).estimate())
    }

    @Test fun sensoraussetzerNehmenNurDieBetroffenenFensterHeraus() {
        val clean = FakeRide().ride(1800, 200.0, 140.0).estimate()!!
        for (gap in listOf<FakeRide.() -> Unit>(
            { ride(20, 200.0, null) }, { ride(20, 200.0, 0.0) },            // Brustgurt fällt aus: kein Wert oder 0
            { ride(20, null, 140.0) },                                       // Leistungsmesser fällt aus
            { ride(1, 2500.0, 140.0) }, { ride(1, 200.0, 250.0) })) {        // unmögliche Einzelwerte
            val e = FakeRide().ride(900, 200.0, 140.0).apply(gap).ride(900, 200.0, 140.0).estimate()!!
            assertEquals(clean.raw, e.raw, 1e-9)
            assertTrue(e.windows < clean.windows)
        }
        // fällt der Puls alle zweieinhalb Minuten aus, bleibt nichts übrig
        val f = FakeRide()
        repeat(20) { f.ride(150, 200.0, 140.0).ride(10, 200.0, null) }
        assertNull(f.estimate())
    }

    /* Rohe Sekundenwerte schwanken draußen immer weit über 10 %. Gemessen wird deshalb die Streuung der
       30-s-Mittel: schnelles Rauschen darf sein, wechselnde Belastung nicht. */
    @Test fun schnellesRauschenIstErlaubtWechselndeBelastungNicht() {
        val rnd = Random(7)
        val noise = FakeRide().ride(1800, 140.0) { 200.0 * (1 + 0.6 * (rnd.nextDouble() - 0.5)) }.estimate()!!
        assertEquals(onePoint(200.0, 140.0), noise.raw, 0.5)
        assertNull(FakeRide().ride(1800, 140.0) { 200.0 * (1 + 0.3 * sin(2 * PI * it / 60)) }.estimate())
        // stetig ansteigende Leistung (+30 W je 90 s, bis 300 W): die Fensterhälften liegen zu weit auseinander
        assertNull(FakeRide().ride(600, 140.0) { 100.0 + it / 3.0 }.estimate())
    }

    @Test fun nurHerzfrequenzVon70Bis100ProzentDerHfmax() {
        assertNull(FakeRide().ride(1200, 120.0, 0.69 * 190).estimate())
        assertNotNull(FakeRide().ride(1200, 150.0, 0.71 * 190).estimate())
        assertNotNull(FakeRide().ride(1200, 300.0, 190.0).estimate())
        assertNull(FakeRide().ride(1200, 300.0, 191.0).estimate())          // über der HFmax: Messfehler oder HFmax falsch
    }

    @Test fun leereUndUnstimmigeReihenStuerzenNichtAb() {
        assertNull(CyclingVo2max.estimate(emptyList(), emptyList(), emptyList(), 190.0, 75.0))
        assertNull(CyclingVo2max.estimate(listOf(null, null), listOf(1.0, 2.0), listOf(1.0, 2.0), 190.0, 75.0))
        val f = FakeRide().ride(1200, 200.0, 140.0)
        assertNull(CyclingVo2max.estimate(f.time, f.watts, f.hr.take(300), 190.0, 75.0))
        // doppelte und rückwärts laufende Zeitstempel zählen nicht
        val t = f.time.toMutableList().also { it[500] = 499.0; it[501] = 10.0; it[502] = null }
        val e = CyclingVo2max.estimate(t, f.watts, f.hr, 190.0, 75.0)!!
        assertEquals(onePoint(200.0, 140.0), e.raw, 1e-9)
    }

    @Test fun gewichtUndHfmaxWirkenInDieRichtigeRichtung() {
        val f = FakeRide().ride(1200, 200.0, 140.0)
        assertTrue(f.estimate(kg = 80.0)!!.raw < f.estimate(kg = 75.0)!!.raw)
        assertTrue(f.estimate(hrMax = 185.0)!!.raw < f.estimate(hrMax = 190.0)!!.raw)
        // Der größte Fehlerhebel: 5 Schläge HFmax verschieben den gezeigten Wert um rund 1,5
        val shown = { h: Double -> CyclingVo2max.toScale(f.estimate(hrMax = h)!!.raw) }
        assertEquals(1.5, shown(195.0) - shown(190.0), 0.1)
    }

    @Test fun hitzeZaehltNurDraussen() {
        assertTrue(CyclingVo2max.isHot(indoor = false, averageTemp = 25.1))
        assertTrue(!CyclingVo2max.isHot(indoor = false, averageTemp = 25.0))
        assertTrue(!CyclingVo2max.isHot(indoor = true, averageTemp = 31.0))
        assertTrue(!CyclingVo2max.isHot(indoor = false, averageTemp = null))
    }

    // ---------------------------------------------------------------- höchster Puls

    private fun FakeRide.peak() = CyclingVo2max.peakHr(time, hr)

    @Test fun hoechsterPulsIstDasBesteZehnSekundenMittel() {
        // 170 steht nur 6 s: mit den besten 4 Nachbarsekunden (168) ergibt das 169,2
        assertEquals(169.2, FakeRide().ride(300, 250.0, 164.0).ride(20, 250.0, 168.0).ride(6, 250.0, 170.0).ride(60, 250.0, 165.0).peak()!!, 1e-9)
        assertEquals(170.0, FakeRide().ride(300, 250.0, 166.0).ride(10, 250.0, 170.0).ride(60, 250.0, 166.0).peak()!!, 1e-9)
        // nur alle vier Sekunden ein Wert: gilt so lange weiter
        assertEquals(170.0, FakeRide().ride(300, 250.0, 166.0, every = 4).ride(40, 250.0, 170.0, every = 4).peak()!!, 1e-9)
    }

    /* Brustgurt verrutscht oder Handgelenksensor verliert den Halt: der Puls springt, statt zu steigen. */
    @Test fun stoerungenSindKeinHoechsterPuls() {
        assertEquals(150.0, FakeRide().ride(300, 250.0, 150.0).ride(30, 250.0, 190.0).ride(300, 250.0, 150.0).peak()!!, 1e-9)
        assertEquals("Anstieg um 5 je Sekunde ist noch möglich", 160.0,
            FakeRide().ride(300, 250.0, 150.0).ride(1, 250.0, 155.0).ride(30, 250.0, 160.0).peak()!!, 1e-9)
        // Nach einer Lücke oder zu Beginn fehlt der Anstieg, an dem sich der Wert prüfen ließe: erst eine Minute später zählt er
        val f = { s: Int -> FakeRide().ride(300, 250.0, 150.0).pause(20).ride(s, 250.0, 175.0) }
        assertEquals(150.0, f(70).peak()!!, 1e-9)
        assertEquals(175.0, f(71).peak()!!, 1e-9)
        assertNull(FakeRide().ride(70, 250.0, 175.0).peak())
        assertEquals(175.0, FakeRide().ride(71, 250.0, 175.0).peak()!!, 1e-9)
        assertEquals("unmögliche Werte zählen nicht", 150.0, FakeRide().ride(300, 250.0, 150.0).ride(200, 250.0, 250.0).peak()!!, 1e-9)
        assertNull(CyclingVo2max.peakHr(emptyList(), emptyList()))
        assertNull(FakeRide().ride(600, 250.0, null).peak())
    }

    // ---------------------------------------------------------------- Verlauf

    @Test fun umrechnungAufAndereHfmaxGleichtEinerNeuenAuswertung() {
        val f = FakeRide().ride(1200, 200.0, 140.0)
        val raw = f.estimate(hrMax = 190.0)!!.raw
        assertEquals(f.estimate(hrMax = 184.0)!!.raw, CyclingVo2max.atHrMax(raw, 190.0, 184.0), 1e-9)
        assertEquals(raw, CyclingVo2max.atHrMax(raw, 190.0, 190.0), 0.0)
    }

    /* Eine neue HFmax ist eine bessere Messung. Ohne gemeinsame Grundlage stünde am Tag der Änderung ein
       Anstieg im Verlauf, den es nie gab. */
    @Test fun geaenderteHfmaxErzeugtKeinenSprung() {
        fun ride(ago: Int, hrMax: Double) = Vo2maxRide("${TODAY.minusDays(ago.toLong())}T09:00:00", Vo2maxStatus.USED,
            FakeRide().ride(1200, 200.0, 140.0).estimate(hrMax = hrMax)!!.raw, 69, 75.0, hrMax)
        val changed = CyclingVo2max.result((1..60).map { ride(it, if (it <= 20) 190.0 else 185.0) }, complete = true, open = 0)
        val always = CyclingVo2max.result((1..60).map { ride(it, 190.0) }, complete = true, open = 0)
        assertEquals(190.0, changed.hrMax!!, 0.0)
        assertEquals(0.0, CyclingVo2max.trend(changed.levels, TODAY)!!, 1e-9)
        changed.levels.zip(always.levels).forEach { (a, b) -> assertEquals(b.value, a.value, 1e-9) }
        assertEquals("auch die Einzelwerte stehen auf derselben Grundlage", 1, changed.rides.map { Math.round(it.raw!! * 1e6) }.toSet().size)
        assertEquals("womit ausgewertet wurde, bleibt erkennbar", 185.0, changed.rides.first().hrMax!!, 0.0)

        // die Angabe aus den Sporteinstellungen geht der jüngsten Fahrt vor
        val set = CyclingVo2max.result((1..60).map { ride(it, 190.0) }, complete = true, open = 0, hrMax = 186.0)
        assertEquals(CyclingVo2max.toScale(FakeRide().ride(1200, 200.0, 140.0).estimate(hrMax = 186.0)!!.raw), set.levels.last().value, 1e-9)
        assertEquals(186.0, set.hrMax!!, 0.0)
    }

    @Test fun aeltereFahrtenVerlierenAnGewicht() {
        val h = CyclingVo2max.history(listOf(Point(100, 60.0, 1.0), Point(100, 64.0, 1.0), Point(114, 50.0, 1.0), Point(114, 50.0, 1.0)))
        // nach der ersten Fahrt reicht das Gewicht (1) noch nicht, nach der dritten (2/e + 1 = 1,74) auch nicht
        assertEquals(listOf(100L, 114L), h.map { it.day })
        assertEquals(CyclingVo2max.toScale(62.0), h[0].value, 1e-9)
        val k = exp(-1.0)
        assertEquals(CyclingVo2max.toScale((2 * k * 62.0 + 100.0) / (2 * k + 2)), h[1].value, 1e-9)
        assertEquals(2 * k + 2, h[1].mass, 1e-9)
    }

    @Test fun kurzeFahrtenZaehlenWeniger() {
        assertEquals(1.0, CyclingVo2max.weightOf(20), 0.0)
        assertEquals(1.0, CyclingVo2max.weightOf(300), 0.0)
        assertEquals(0.25, CyclingVo2max.weightOf(5), 0.0)
    }

    @Test fun keinStandNutztSpaetereFahrten() {
        val rnd = Random(3)
        val all = (0 until 60).map { Point(it * 2L, 55 + 6 * rnd.nextDouble(), 0.2 + 0.8 * rnd.nextDouble()) }
        val full = CyclingVo2max.history(all)
        for (n in listOf(5, 17, 40)) {
            val part = CyclingVo2max.history(all.take(n))
            assertEquals(full.take(part.size), part)
        }
    }

    @Test fun reihenfolgeDerAuswertungIstGleichgueltig() {
        val rides = (1..40).map { Vo2maxRide("${TODAY.minusDays(it.toLong())}T0${it % 10}:00:00", Vo2maxStatus.USED, 50.0 + it % 7, 25) } +
            Vo2maxRide("${TODAY.minusDays(3)}T18:00:00", Vo2maxStatus.HOT)
        val a = CyclingVo2max.result(rides, complete = true, open = 0)
        val b = CyclingVo2max.result(rides.shuffled(Random(5)), complete = true, open = 0)
        assertEquals(a, b)
        assertEquals(41, a.rides.size)
        assertEquals(a.rides.map { it.start }.sorted(), a.rides.map { it.start })
    }

    private fun level(ago: Long, value: Double, mass: Double = 6.0) = Level(TODAY.toEpochDay() - ago, value, mass)

    @Test fun trendVergleichtMitDemStandVor28Tagen() {
        assertEquals(3.0, CyclingVo2max.trend(listOf(level(40, 50.0), level(28, 51.0), level(27, 60.0), level(2, 54.0)), TODAY)!!, 1e-9)
        assertNull(CyclingVo2max.trend(emptyList(), TODAY))
        // seit 28 Tagen nichts Neues, oder der Vergleichsstand war damals selbst schon alt
        assertNull(CyclingVo2max.trend(listOf(level(60, 50.0), level(28, 51.0)), TODAY))
        assertNull(CyclingVo2max.trend(listOf(level(57, 50.0), level(2, 51.0)), TODAY))
        assertNotNull(CyclingVo2max.trend(listOf(level(56, 50.0), level(2, 51.0)), TODAY))
    }

    @Test fun derStandAltertOhneNeueFahrten() {
        val l = level(0, 55.0, mass = 6.0)
        fun after(days: Double) = CyclingVo2max.levelQuality(l, TODAY.plusDays(days.toLong()))
        assertEquals(Quality.GOOD, after(0.0))
        assertEquals(Quality.GOOD, after(14 * ln(6.0 / 4)))                 // 5 Tage
        assertEquals(Quality.FAIR, after(14 * ln(6.0 / 4) + 1))
        assertEquals(Quality.FAIR, after(14 * ln(6.0 / 2)))                 // 15 Tage
        assertEquals(Quality.LOW, after(14 * ln(6.0 / 2) + 1))
        assertEquals(Quality.GOOD, CyclingVo2max.levelQuality(l, LocalDate.of(2000, 1, 1)))   // Uhr verstellt: kein Absturz
    }

    @Test fun gueteEinerFahrtNachNutzbarerZeit() {
        assertEquals(listOf(Quality.LOW, Quality.LOW, Quality.FAIR, Quality.FAIR, Quality.GOOD),
            listOf(1, 9, 10, 19, 20).map { CyclingVo2max.rideQuality(it) })
    }
}
