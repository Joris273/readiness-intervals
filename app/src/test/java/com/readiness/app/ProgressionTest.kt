package com.readiness.app

import com.readiness.app.domain.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Formaufbau: Verdikt, Versuchserkennung („Maximum braucht Maximalversuch“), EF-Bereinigung. */
class ProgressionTest {

    private fun progScen(c0: Double, c1: Double, ef0: Double, ef1: Double,
                         dec0: Double, dec1: Double, lc0: Int? = null, lc1: Int? = null): Progression {
        val wl = (119 downTo 0).map { WellnessDay(d(it), c0 + (c1 - c0) * (119 - it) / 119.0, 50.0, 44.0, 42.0, 23400.0, 71.0) }
        val ss = (83 downTo 0 step 3).map { i ->
            val rec = i < 42
            val tq = if (lc0 != null) TorqueMetrics(
                d60 = if (rec) lc1 else lc0, n60 = 3,
                d300 = if (rec) (lc1!! * 0.8).toInt() else (lc0 * 0.8).toInt(), n300 = 2, p300 = 300,
                efficiency = if (rec) 1.80 * (lc1!!.toDouble() / lc0) else 1.80, peakTorque30s = 44.0) else null
            ride(i, 80.0, 0.72, 5400.0, mapOf(1 to 1800, 2 to 2600, 4 to 400),
                np = (if (rec) ef1 else ef0) * 140, dec = if (rec) dec1 else dec0, tq = tq)
        }
        return ProgressionAnalyzer.analyze(wl, ss, AnalysisConfig(cycles = 1), TODAY)
    }

    private fun verdict(expect: ProgressionVerdict, p: Progression) =
        assertEquals("drivers=${p.drivers} decliners=${p.decliners}", expect, p.verdict)

    @Test fun aufbau() = verdict(ProgressionVerdict.PRODUCTIVE, progScen(45.0, 62.0, 1.60, 1.70, 5.5, 1.8, 300, 330))
    @Test fun nurKraftSteigt() = verdict(ProgressionVerdict.FOCUSED, progScen(57.0, 57.0, 1.65, 1.65, 4.0, 4.0, 300, 330))
    @Test fun plateau() = verdict(ProgressionVerdict.PLATEAU, progScen(57.0, 57.0, 1.65, 1.65, 4.0, 4.0, 320, 320))
    @Test fun lastHochAntwortFaellt() = verdict(ProgressionVerdict.LOAD_UP_RESPONSE_DOWN, progScen(45.0, 62.0, 1.70, 1.58, 3.2, 5.4, 340, 305))
    @Test fun taper() = verdict(ProgressionVerdict.DELOAD_WORKS, progScen(65.0, 52.0, 1.62, 1.68, 4.2, 3.6, 310, 325))
    @Test fun detraining() = verdict(ProgressionVerdict.DETRAINING, progScen(65.0, 50.0, 1.70, 1.58, 3.4, 4.6, 340, 305))
    /* Gleiche Last, fallende Antwort ist kein Plateau, sondern ein Warnsignal. */
    @Test fun gleicheLastAntwortFaellt() = verdict(ProgressionVerdict.RESPONSE_DOWN, progScen(57.0, 57.0, 1.70, 1.58, 3.4, 4.6, 340, 305))
    /* Weniger Last ohne messbare Antwort ist kein Beleg, dass die Entlastung „wirkt". */
    @Test fun wenigerLastMarkerUnveraendert() = verdict(ProgressionVerdict.LOAD_DOWN_HOLDING, progScen(65.0, 52.0, 1.65, 1.65, 4.0, 4.0, 320, 320))
    /* Rampe: die Last steigt, die Antwort ist noch nicht da — Reiz gesetzt, Wirkung offen. */
    @Test fun rampeOhneAntwortIstReizAusstehend() = verdict(ProgressionVerdict.STIMULUS_PENDING, progScen(45.0, 62.0, 1.65, 1.65, 4.0, 4.0, 320, 320))

    /* eFTP je Einheit (Leistungsmodell) als Marker: Anstieg über das Vergleichsfenster, sonst gleiche Reihe. */
    /** eFTP je Fenster; [tested] = in beiden Fenstern ein ungeplanter harter Antritt (IF ≥ 0,85), sonst nur lockere Fahrten. */
    private fun eftpScen(e0: Double, e1: Double, tested: Boolean = true): Progression {
        val wl = (119 downTo 0).map { WellnessDay(d(it), 57.0, 57.0, 44.0, 42.0, 23400.0, 71.0) }
        val ss = (83 downTo 0 step 3).map { i ->
            ride(i, 80.0, if (tested && i % 9 == 2) 0.90 else 0.72, 5400.0, mapOf(1 to 1800, 2 to 2600), np = 230.0, dec = 4.0,
                eftp = if (i < 42) e1 else e0)
        }
        return ProgressionAnalyzer.analyze(wl, ss, AnalysisConfig(cycles = 1), TODAY)
    }

    /* Ohne Maximalversuch im älteren Fenster war der alte Wert keine Grenze: ein Anstieg zählt nicht. */
    @Test fun eftpAnstiegOhneAlteGrenzeZaehltNicht() {
        val p = eftpScen(270.0, 290.0, tested = false)
        assertTrue(p.eftpSuppressedNoPrevAttempt)
        assertNull(p.eftpDeltaPct)
        assertFalse(Marker.EFTP in p.drivers)
    }

    @Test fun eftpAnstiegWirdAlsMarkerGezaehlt() {
        val p = eftpScen(270.0, 290.0)
        assertEquals(290, p.eftpNow)
        assertEquals(270, p.eftpPrev)
        assertTrue("eFTP als Treiber: ${p.drivers}", p.drivers.contains(Marker.EFTP))
    }

    /* Konsensregel: EIN Marker knapp über seinem Band ist bei sieben beobachteten kein Beleg.
       Das Urteil bleibt „Plateau", ausgewiesen als schwacher Einzelmarker — der Text nennt ihn. */
    @Test fun einzelnerEftpAnstiegBleibtPlateauMitHinweis() {
        val p = eftpScen(270.0, 290.0)
        assertEquals(ProgressionVerdict.PLATEAU, p.verdict)
        assertEquals(ResponseBasis.WEAK_SINGLE, p.responseBasis)
        assertEquals(Marker.EFTP, p.weakMarker)
    }

    // ---- Versuchserkennung: ein Maximum belegt eine untere Schranke ----

    private fun tq(d60: Int, ratio: Double) = TorqueMetrics(
        d60 = d60, n60 = 20,                       // viel Exposition, das war der alte Trugschluss
        d300 = (d60 / ratio).toInt(), n300 = 8,
        p300 = 300, efficiency = 1.80, efficiencyHr = 150, peakTorque30s = 44.0)

    private fun kraftScen(d60Old: Int, ratioOld: Double, d60New: Int, ratioNew: Double): Progression {
        val ss = (83 downTo 0 step 3).map { i ->
            val rec = i < 42
            ride(i, 80.0, 0.72, 5400.0, mapOf(1 to 1800, 2 to 2600, 4 to 400),
                np = 231.0, dec = 4.0, tq = if (rec) tq(d60New, ratioNew) else tq(d60Old, ratioOld))
        }
        return ProgressionAnalyzer.analyze(wellnessSeries(), ss, AnalysisConfig(cycles = 1), TODAY)
    }
    private fun d60Of(p: Progression) = p.durations.first { it.key == DurationKey.D60 }

    /** Der gemeldete Fall: vorher 1-min-Profil, jetzt nur 5×5 min — Bestwert 20 % tiefer. */
    @Test fun scheinrueckgangWirdVerworfen() {
        val p = kraftScen(312, 1.25, 248, 1.05)
        assertNull(d60Of(p).deltaPct)
        assertTrue(d60Of(p).suppressedNoAttempt)
        assertEquals(0, d60Of(p).attemptsNow)
        assertEquals(14, d60Of(p).attemptsPrev)
        assertFalse(p.markersUsed.contains(Marker.D60))
        assertTrue(p.noAttemptMarkers.contains(Marker.D60))
    }

    @Test fun echterRueckgangZaehlt() {
        val p = kraftScen(312, 1.25, 280, 1.25)
        assertTrue((d60Of(p).deltaPct ?: 0.0) < -5)
        assertTrue(p.markersUsed.contains(Marker.D60))
    }

    @Test fun anstiegOhneVersuchZaehlt() {
        val p = kraftScen(280, 1.25, 312, 1.05)
        assertNotNull(d60Of(p).deltaPct)
        assertFalse(d60Of(p).suppressedNoAttempt)
        assertTrue(p.markersUsed.contains(Marker.D60))
    }

    @Test fun profilUndHfTest() {
        assertTrue(EffortQuality.isAttempt(TorqueMetrics(d60 = 300, d300 = 240), DurationKey.D60, null))
        assertFalse(EffortQuality.isAttempt(TorqueMetrics(d60 = 252, d300 = 240), DurationKey.D60, null))
        assertTrue(EffortQuality.isAttempt(TorqueMetrics(d300 = 250, efficiencyHr = 172), DurationKey.D300, 175.0))
        assertFalse(EffortQuality.isAttempt(TorqueMetrics(d300 = 250, efficiencyHr = 148), DurationKey.D300, 175.0))
    }

    // ---- HF-Decke, NP, Rolle ----

    /* Ein einzelner Artefaktwert darf die HF-Decke nicht dauerhaft anheben (M7). */
    @Test fun hfDeckeRobustGegenArtefakt() {
        val normal = (1..20).map { ride(it * 3, tq = TorqueMetrics(d300 = 250, efficiencyHr = 165 + it % 6)) }
        val clean = EffortQuality.hrCeiling(normal)!!
        val withSpike = EffortQuality.hrCeiling(normal + ride(1, tq = TorqueMetrics(d300 = 250, efficiencyHr = 205)))!!
        assertTrue("Decke $clean → $withSpike", withSpike - clean < 2.0)
        assertEquals(clean, EffortQuality.hrCeiling(normal + ride(2, tq = TorqueMetrics(efficiencyHr = 235)))!!, 1e-9)
    }

    /* Ohne echte NP keine aerobe Effizienz — Durchschnittsleistung ist kein Ersatz (M6). */
    @Test fun keinNpFallbackAufDurchschnittsleistung() {
        val dto = com.readiness.app.data.ActivityDto(id = "x", averageWatts = 200.0)
        assertNull(dto.normalizedPower)
        assertEquals(200.0, dto.avgPower!!, 0.0)
    }

    /* Rolle bei gleicher Form mit höherer HF: gemischt in beiden Fenstern → Versatz heraus. */
    @Test fun rollenVersatzWirdHerausgerechnet() {
        val ss = (83 downTo 0 step 3).mapIndexed { k, i ->
            val indoor = k % 2 == 0
            // Rolle: NP/HF 1,55 statt 1,65; im aktuellen Fenster mehr Rolle als vorher
            val trainer = if (i < 42) k % 3 != 0 else indoor && k % 4 == 0
            ride(i, 80.0, 0.72, 5400.0, mapOf(1 to 1800, 2 to 2600), np = 140 * (if (trainer) 1.55 else 1.65),
                hr = 140.0, dec = 4.0, trainer = trainer)
        }
        val p = ProgressionAnalyzer.analyze(wellnessSeries(), ss, AnalysisConfig(cycles = 1), TODAY)
        assertEquals(EfEnvironment.MIXED_ADJUSTED, p.efEnvironment)
        assertTrue("EF-Delta ${p.efDeltaPct}", kotlin.math.abs(p.efDeltaPct ?: 99.0) < 1.0)
    }

    /* Intervalleinheiten liegen meist unter IF 0,85, taugen aber weder für NP/HF (die HF hinkt
       hinterher) noch für die Entkopplung (erste gegen zweite Hälfte misst den Aufbau der
       Einheit). Sie dürfen den aeroben Vergleich nicht verschieben. */
    @Test fun intervalleinheitenBleibenAusEffizienzUndEntkopplung() {
        val steady = (83 downTo 0 step 3).map { i ->
            ride(i, 80.0, 0.72, 5400.0, mapOf(1 to 1800, 2 to 2600, 4 to 400), np = 231.0, hr = 140.0, dec = 4.0)
        }
        // im aktuellen Fenster zusätzlich 4×8 min an der Schwelle: NP/HF scheinbar besser, „Entkopplung" 12 %
        val hard = (40 downTo 1 step 6).map { i ->
            ride(i, 95.0, 0.80, 5400.0, mapOf(1 to 1500, 2 to 1900, 4 to 1920), np = 260.0, hr = 138.0, dec = 12.0)
                .copy(id = "iv$i")
        }
        val base = ProgressionAnalyzer.analyze(wellnessSeries(), steady, AnalysisConfig(cycles = 1), TODAY)
        val mixed = ProgressionAnalyzer.analyze(wellnessSeries(), steady + hard, AnalysisConfig(cycles = 1), TODAY)
        assertEquals(base.efN, mixed.efN)
        assertEquals(base.decN, mixed.decN)
        assertEquals(base.efDeltaPct!!, mixed.efDeltaPct!!, 1e-9)
        assertEquals(base.decDeltaPp!!, mixed.decDeltaPp!!, 1e-9)
    }

    /* Gegenläufige Marker: die Bilanz zählt je FAMILIE. Drei Kraftmarker aus denselben
       Einheiten sind ein Beleg, nicht drei — sonst überstimmen sie Effizienz und Entkopplung. */
    @Test fun bilanzZaehltJeFamilie() {
        val p = progScen(57.0, 57.0, 1.70, 1.60, 3.0, 6.0, 300, 345)
        assertEquals(ResponseBasis.BALANCE, p.responseBasis)
        assertTrue(p.drivers.all { it.family == MarkerFamily.STRENGTH })
        assertEquals(setOf(Marker.AEROBIC_EF, Marker.DECOUPLING), p.decliners.toSet())
        assertEquals(0, p.response)
    }

    // ---- Trittfrequenz als Störgröße der aeroben Effizienz ----

    /** Gleiche Intensität; die Kadenz streut in beiden Fenstern und liegt im aktuellen rund 12 rpm höher. */
    private fun cadenceScen(gainNow: Double, withCadence: Boolean = true): Progression {
        val ss = (83 downTo 0 step 3).mapIndexed { k, i ->
            val rec = i < 42
            val cad = (if (rec) 94.0 else 82.0) + listOf(-6.0, 0.0, 6.0)[k % 3]
            // höhere Frequenz kostet Herzfrequenz: −0,4 % NP/HF je rpm
            val ef = 1.65 * (1 - 0.004 * (cad - 85)) * (if (rec) 1 + gainNow else 1.0)
            ride(i, 80.0, 0.72, 5400.0, mapOf(1 to 1800, 2 to 2600), np = 140.0 * ef, hr = 140.0, dec = 4.0)
                .copy(avgCadence = cad.takeIf { withCadence })
        }
        return ProgressionAnalyzer.analyze(wellnessSeries(), ss, AnalysisConfig(cycles = 1), TODAY)
    }

    /* Unveränderte Form, nur höhere Trittfrequenz: roh ein Rückgang von knapp 5 %, den es nicht gibt. */
    @Test fun trittfrequenzWirdHerausgerechnet() {
        val raw = cadenceScen(0.0, withCadence = false)
        assertFalse(raw.efCadenceAdjusted)
        assertTrue("roh ${raw.efDeltaPct}", raw.efDeltaPct!! < -4.0)
        assertTrue(Marker.AEROBIC_EF in raw.decliners)

        val p = cadenceScen(0.0)
        assertTrue(p.efCadenceAdjusted)
        assertEquals(82.0, p.efCadPrev!!, 1e-9)
        assertEquals(94.0, p.efCadNow!!, 1e-9)
        assertTrue("bereinigt ${p.efDeltaPct}", abs(p.efDeltaPct!!) < 1.0)
        assertFalse(Marker.AEROBIC_EF in p.decliners)
    }

    /* Die Bereinigung darf echten Fortschritt nicht schlucken: 6 % effizienter UND höhere Kadenz. */
    @Test fun echterFortschrittBleibtTrotzKadenzbereinigung() {
        val p = cadenceScen(0.06)
        assertTrue(p.efCadenceAdjusted)
        assertTrue("EF-Delta ${p.efDeltaPct}", p.efDeltaPct!! in 5.0..7.0)
        assertTrue(Marker.AEROBIC_EF in p.drivers)
    }

    /* Mit wenigen Einheiten ist die eigene Kadenz-Steigung nicht schätzbar: die Bereinigung
       erzeugte dann mehr Fehlsignale, als sie verhindert (gemessen, siehe ScoringParams). Die
       Kadenz wird ausgewiesen, aber nicht herausgerechnet. */
    @Test fun wenigeEinheitenWerdenNichtKadenzbereinigt() {
        val ss = (81 downTo 0 step 9).mapIndexed { k, i ->          // zehn Einheiten
            ride(i, 80.0, 0.72, 5400.0, mapOf(1 to 1800, 2 to 2600), np = 231.0, hr = 140.0, dec = 4.0)
                .copy(avgCadence = 80.0 + 4 * (k % 4))
        }
        val p = ProgressionAnalyzer.analyze(wellnessSeries(), ss, AnalysisConfig(cycles = 1), TODAY)
        assertEquals(10, p.efN + p.efNPrev)
        assertFalse(p.efCadenceAdjusted)
        assertNotNull(p.efCadNow)
        assertNotNull(p.efCadPrev)
    }

    /* Fällt die Kadenz mit dem Zeitraum zusammen (keine Streuung innerhalb der Fenster), lässt
       sie sich von einer echten Veränderung nicht trennen: dann wird NICHT bereinigt. */
    @Test fun kadenzOhneStreuungImFensterWirdNichtBereinigt() {
        val ss = (83 downTo 0 step 3).map { i ->
            ride(i, 80.0, 0.72, 5400.0, mapOf(1 to 1800, 2 to 2600), np = 231.0, hr = 140.0, dec = 4.0)
                .copy(avgCadence = if (i < 42) 94.0 else 82.0)
        }
        val p = ProgressionAnalyzer.analyze(wellnessSeries(), ss, AnalysisConfig(cycles = 1), TODAY)
        assertFalse(p.efCadenceAdjusted)
        assertEquals(0.0, p.efDeltaPct!!, 1e-9)
    }

    // ---- Multiplizität: viele verrauschte Marker ohne echten Effekt ----

    /**
     * Zwölf Wochen gleiche Last und gleiche wahre Leistung; jeder Marker streut nur so,
     * wie er es in echten Daten tut (EF ≈ 7,5 %, Entkopplung einige Prozentpunkte, Maxima
     * und Kraft-Effizienz ≈ 5 %). Jede „Verbesserung" ist hier ein Fehlurteil.
     */
    private fun noisyNoEffect(seed: Int, gainNow: Double = 0.0, cadence: Boolean = false): Progression {
        val n = Noise(seed)
        // eigener Generator: die übrigen Zufallswerte bleiben mit und ohne Kadenz dieselben
        val c = Noise(seed + 100_000)
        val ss = (83 downTo 0 step 3).map { i ->
            val g = if (i < 42) 1 + gainNow else 1.0
            val d60 = (330 * g * (1 + 0.05 * n.gauss())).toInt()
            val tq = TorqueMetrics(d60 = d60, n60 = 3, d300 = (d60 / 1.25 * (1 + 0.03 * n.gauss())).toInt(), n300 = 2,
                d600 = (d60 / 1.38 * (1 + 0.03 * n.gauss())).toInt(), n600 = 1, p300 = 300,
                efficiency = 1.80 * g * (1 + 0.05 * n.gauss()), efficiencyHr = 150, peakTorque30s = 44.0)
            ride(i, 80.0, 0.72, 5400.0, mapOf(1 to 1800, 2 to 2600, 4 to 400),
                np = 140 * 1.65 * g * (1 + 0.075 * n.gauss()), dec = 3.0 + 3.0 * n.gauss(), tq = tq)
                .copy(avgCadence = if (cadence) 85 + 5 * c.gauss() else null)
        }
        return ProgressionAnalyzer.analyze(wellnessSeries(), ss, AnalysisConfig(cycles = 1), TODAY)
    }

    /* Die Kadenz ist ein weiterer geschätzter Koeffizient. Hat sie gar keinen Einfluss, darf die
       Bereinigung weder Scheinfortschritt erzeugen noch echten verdecken. */
    @Test fun kadenzOhneEinflussVerschiebtDieQuotenNicht() {
        val runs = 300
        val pos = setOf(ProgressionVerdict.PRODUCTIVE, ProgressionVerdict.FOCUSED)
        val falsePos = (1..runs).count { noisyNoEffect(it, cadence = true).verdict in pos }.toDouble() / runs
        val found = (1..runs).count { noisyNoEffect(it, gainNow = 0.08, cadence = true).verdict in pos }.toDouble() / runs
        println("Mit Kadenzbereinigung: Scheinfortschritt ${"%.1f".format(falsePos * 100)} %, " +
            "echter Fortschritt erkannt ${"%.1f".format(found * 100)} %")
        assertTrue("Scheinfortschritt: $falsePos", falsePos < 0.10)
        assertTrue("erkannt: $found", found >= 0.80)
    }

    /* Gegenprobe: eine echte Verbesserung von 8 % in Effizienz und Kraft wird trotz
       strengerer Bänder erkannt. */
    @Test fun echterFortschrittWirdErkannt() {
        val runs = 300
        val found = (1..runs).count {
            noisyNoEffect(it, gainNow = 0.08).verdict in setOf(ProgressionVerdict.PRODUCTIVE, ProgressionVerdict.FOCUSED)
        }
        val rate = found.toDouble() / runs
        println("Echter Fortschritt (+8 %) erkannt: ${"%.1f".format(rate * 100)} %")
        assertTrue("erkannt: $rate", rate >= 0.80)
    }

    @Test fun keinScheinfortschrittDurchRauschen() {
        val runs = 300
        val positive = (1..runs).count {
            noisyNoEffect(it).verdict in setOf(ProgressionVerdict.PRODUCTIVE, ProgressionVerdict.FOCUSED)
        }
        val rate = positive.toDouble() / runs
        println("Scheinfortschritt ohne echten Effekt: ${"%.1f".format(rate * 100)} %")
        assertTrue("Fehlurteil „Verbesserung“: $rate", rate < 0.10)
    }

    /* NP/HF wächst mit der Intensität. Beide Fenster haben DIESELBE wahre Effizienz
       (1,50 + Intensität − 0,60), nur bei 0,65 gegen 0,80 gefahren. Roh ergäbe das
       +9,7 %, also einen Fortschritt, den es nicht gibt. */
    @Test fun intensitaetWirdHerausgerechnet() {
        val ss = (83 downTo 0 step 3).mapIndexed { k, i ->
            val rec = i < 42
            val inten = if (rec) (if (k % 2 == 0) 0.77 else 0.83) else (if (k % 2 == 0) 0.62 else 0.68)
            ride(i, 80.0, inten, 5400.0, mapOf(1 to 1800, 2 to 2600),
                np = 140.0 * (1.50 + inten - 0.60), hr = 140.0, dec = 4.0)
        }
        val p = ProgressionAnalyzer.analyze(wellnessSeries(), ss, AnalysisConfig(cycles = 1), TODAY)
        assertTrue(p.efIntensityAdjusted)
        assertTrue("EF-Delta ${p.efDeltaPct}", abs(p.efDeltaPct ?: 99.0) < 1.0)
    }

    /* Umgekehrt: härter gefahren UND 6 % effizienter. Ohne Fensterterm schluckte die gemeinsame
       Steigung den Fortschritt fast vollständig (rund +1 % statt +6 %). */
    @Test fun echterFortschrittWirdNichtAlsIntensitaetseffektWegbereinigt() {
        val ss = (83 downTo 0 step 3).mapIndexed { k, i ->
            val rec = i < 42
            val inten = if (rec) (if (k % 2 == 0) 0.77 else 0.83) else (if (k % 2 == 0) 0.62 else 0.68)
            ride(i, 80.0, inten, 5400.0, mapOf(1 to 1800, 2 to 2600),
                np = 140.0 * (1.50 + inten - 0.60) * (if (rec) 1.06 else 1.0), hr = 140.0, dec = 4.0)
        }
        val p = ProgressionAnalyzer.analyze(wellnessSeries(), ss, AnalysisConfig(cycles = 1), TODAY)
        assertTrue(p.efIntensityAdjusted)
        assertTrue("EF-Delta ${p.efDeltaPct}", (p.efDeltaPct ?: 0.0) in 5.0..7.0)
        assertTrue(Marker.AEROBIC_EF in p.drivers)
    }
}
