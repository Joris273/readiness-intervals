package com.readiness.app

import com.readiness.app.domain.AnalysisConfig
import com.readiness.app.domain.ScoringParams
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fehlalarmquote und Trennschärfe bei REALISTISCHEM Rauschen.
 *
 * Jede Reihe ist eine unabhängige, 120 Tage lange Wellness-Historie mit typischer
 * Tag-zu-Tag-Streuung (Ln-rMSSD SD 0,08, Ruhepuls SD 2,5 bpm). Bewertet wird jeweils
 * der letzte Tag. Seeds sind fest, das Ergebnis ist reproduzierbar.
 *
 * Ausgangslage vor der Korrektur (dieselben 500 Reihen): an unauffälligen Tagen 39,4 %
 * nicht GRÜN, nach einem harten Tag 33,8 % ROT — das Tagesflag bei 0,5 SWC hat
 * Rauschen als Erholungsdefizit gelesen.
 */
class MonteCarloTest {

    private val runs = 500

    /** Unauffällige Physiologie, kein Training: fast immer GRÜN, praktisch nie ROT. */
    /*
     * Grenzen = gemessene Quote ± ca. 2,5 Standardfehler (binomial, n = 500). Messwerte stammen aus
     * dem Lauf dieser Suite (Dezember 2026, feste Seeds). Quoten nahe 0 erhalten eine feste
     * Obergrenze, weil der Standardfehler dort 0 wäre.
     */

    /** Unauffällige Physiologie, kein Training: fast immer GRÜN, praktisch nie ROT. Gemessen: 5,8 % nicht GRÜN, 0,0 % ROT. */
    @Test fun unauffaelligeTage() {
        val r = rates(runs) { seed -> noisyWellness(seed) to emptyList() }
        println("Unauffällig:              $r")
        assertTrue("nicht GRÜN: $r", r.notGreen < 0.085)
        assertTrue("ROT: $r", r.red < 0.01)
    }

    /** Nach einem harten Tag bei unauffälliger Physiologie: kein erzwungener Ruhetag. Gemessen: 32,2 % nicht GRÜN, 3,2 % ROT. */
    @Test fun nachHartemTag() {
        val r = rates(runs) { seed -> noisyWellness(seed) to listOf(intervals(1)) }
        println("Nach hartem Tag:          $r")
        assertTrue("ROT: $r", r.red < 0.05)
        assertTrue("nicht GRÜN: $r", r.notGreen < 0.37)
    }

    /** Echte Absenkung um 2 SD über fünf Tage muss erkannt werden. Gemessen: 88,4 % nicht GRÜN. */
    @Test fun echteSuppressionWirdErkannt() {
        val r = rates(runs) { seed -> noisyWellness(seed, lnHrvShiftSd = -2.0, shiftDays = 5) to emptyList() }
        println("Suppression −2 SD × 5 T.: $r")
        assertTrue("erkannt: $r", r.notGreen >= 0.85)
    }

    /**
     * KLEINER EFFEKT: −1 SD über sieben Tage, unabhängige Tage. Gemessen wird die Erkennung durch
     * die Trendregel selbst (hrvSuppressed), nicht die Ampel — die Ampel mischt Fehlalarme und
     * andere Regeln hinein. Ehrlich benannt: das ist die BEGRENZTE Trennschärfe der Regel. Eine
     * Absenkung dieser Größe wird nur etwa in jedem zweiten Fall erkannt; sie ist im Alltag mit
     * einem Wochenblick besser sichtbar als mit einem Tagesurteil. Der Wächter verhindert nur,
     * dass die Trennschärfe weiter sinkt.
     */
    @Test fun kleinerEffektWirdBegrenztErkannt() {
        val base = (1..runs).count { seed -> evaluate(wl = noisyWellness(seed)).metrics.hrvSuppressed }.toDouble() / runs
        val shifted = (1..runs).count { seed ->
            evaluate(wl = noisyWellness(seed, lnHrvShiftSd = -1.0, shiftDays = 7)).metrics.hrvSuppressed
        }.toDouble() / runs
        println("Kleiner Effekt −1 SD × 7 T.: Trend erkannt ${"%.1f".format(shifted * 100)} %, ohne Effekt (Fehlalarm) ${"%.1f".format(base * 100)} %")
        assertTrue("Trennschärfe $shifted", shifted >= SMALL_EFFECT_MIN)
        assertTrue("Fehlalarm $base", base < SMALL_EFFECT_FALSE_MAX)
    }

    /**
     * Dieselben Fragen mit AUTOKORRELIERTEN Tagen. Echte Ln-rMSSD ist von Tag zu Tag
     * korreliert; das 7-Tage-Mittel streut dann stärker als bei unabhängigen Tagen, und die
     * Trendschwelle wird häufiger zufällig gerissen. Die Szenarien oben sind damit die
     * günstige Annahme, dieses die realistischere. Die erste Reihe startet bei null statt in
     * der stationären Verteilung — nach 120 Tagen ohne Belang.
     */
    private val ar = NoiseSpec(lnHrvRho = 0.4)

    /** Gemessen: 12,4 % nicht GRÜN, 0,4 % ROT. */
    @Test fun unauffaelligeTageAutokorreliert() {
        val r = rates(runs) { seed -> noisyWellness(seed, ar) to emptyList() }
        println("Unauffällig, AR(1) ρ=0,4: $r")
        assertTrue("nicht GRÜN: $r", r.notGreen < AR_NOT_GREEN_MAX)
        assertTrue("ROT: $r", r.red < 0.015)
    }

    /** Gemessen: 85,6 % nicht GRÜN. */
    @Test fun echteSuppressionAutokorreliert() {
        val r = rates(runs) { seed -> noisyWellness(seed, ar, lnHrvShiftSd = -2.0, shiftDays = 5) to emptyList() }
        println("Suppression, AR(1) ρ=0,4: $r")
        assertTrue("erkannt: $r", r.notGreen >= 0.82)
    }

    /**
     * AUSREISSERNÄCHTE wie in echten Daten (11,5 % der Nächte, −2 bis −6,5 SD). Die Referenz
     * verwirft sie; das 7-Tage-Fenster muss dasselbe tun. Ohne den Filter im Fenster trägt eine
     * einzelne Nacht den „Trend" eine Woche lang — gemessen an echten Daten 27 % der Tage
     * „unterdrückt". Der Test rechnet beide Varianten: nur so belegt er, dass er den Fehler
     * überhaupt unterscheiden kann.
     */
    private val skewed = NoiseSpec(outlierShare = 0.115)

    private fun suppressedShare(params: ScoringParams, shiftSd: Double = 0.0, shiftDays: Int = 0): Double {
        val cfg = AnalysisConfig(params = params)
        return (1..runs).count { seed ->
            evaluate(cfg = cfg, wl = noisyWellness(seed, skewed, shiftSd, shiftDays)).metrics.hrvSuppressed
        }.toDouble() / runs
    }

    @Test fun ausreissernaechteTragenKeinenTrend() {
        val d = ScoringParams.DEFAULT
        val mit = suppressedShare(d)
        val ohne = suppressedShare(d.copy(hrv = d.hrv.copy(trendOutlierFilter = false)))
        println("Ausreißernächte: unterdrückt mit Filter ${"%.1f".format(mit * 100)} %, ohne ${"%.1f".format(ohne * 100)} %")
        assertTrue("mit Filter im Fenster: $mit", mit < OUTLIER_SUPPRESSED_MAX)
        assertTrue("ohne Filter muss der Fehler sichtbar sein: $ohne", ohne > 2 * OUTLIER_SUPPRESSED_MAX)
    }

    /** Der Filter darf eine echte Absenkung nicht verschlucken: −2 SD über sieben Tage. */
    @Test fun echteSuppressionTrotzAusreissernaechten() {
        val erkannt = suppressedShare(ScoringParams.DEFAULT, shiftSd = -2.0, shiftDays = 7)
        println("Ausreißernächte, Suppression −2 SD × 7 T.: erkannt ${"%.1f".format(erkannt * 100)} %")
        assertTrue("erkannt: $erkannt", erkannt >= OUTLIER_DETECTED_MIN)
    }

    private companion object {
        /** Gemessen (Dezember 2026): 4,6 % mit Filter, 25,4 % ohne. Grenze = Messwert + rund 2,5 Standardfehler. */
        const val OUTLIER_SUPPRESSED_MAX = 0.07
        /** Gemessen: 90,8 %. Grenze = Messwert − rund 2,5 Standardfehler. */
        const val OUTLIER_DETECTED_MIN = 0.875
        /** Gemessen 12,4 % nicht GRÜN bei AR(1) ρ = 0,4 (unabhängige Tage: 5,8 %). Grenze = Messwert + rund 2,5 SE. */
        const val AR_NOT_GREEN_MAX = 0.16
        /**
         * Kleiner Effekt (−1 SD × 7 T.): gemessen 58,6 % Trend-Erkennung, 1,8 % Fehlalarm ohne Effekt
         * (Dezember 2026). Grenzen = Messwert ∓ rund 2,5 Standardfehler. Wächter, kein Ziel.
         */
        const val SMALL_EFFECT_MIN = 0.53
        const val SMALL_EFFECT_FALSE_MAX = 0.035
    }
}
