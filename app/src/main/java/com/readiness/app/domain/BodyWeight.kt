package com.readiness.app.domain

import java.time.LocalDate
import kotlin.math.max

/** Ein Tag der Gewichtsreihe: der Wiegewert (falls gewogen) und das 7-Tage-Mittel bis zu diesem Tag. */
data class WeightPoint(val date: String, val kg: Double? = null, val mean7: Double? = null)

/**
 * @param referenceKg Bezugsgewicht für relative Leistung: Mittel der Wiegetage der letzten
 *   sieben Tage, sonst die letzte Messung
 * @param trendKgPerWeek Steigung über die letzten vier Wochen; null bei zu wenigen Wiegetagen
 * @param dailySd übliche Abweichung eines Wiegewerts vom Mittel der sieben Tage davor
 * @param acuteDropKg wie weit der heutige Wert unter dem Mittel der Vortage liegt (nur bei Messung von heute)
 */
data class WeightStatus(
    val latestKg: Double,
    val latestDate: String,
    val ageDays: Int,
    val referenceKg: Double,
    val mean7: Double? = null,
    val trendKgPerWeek: Double? = null,
    val trendPctPerWeek: Double? = null,
    val dailySd: Double = 0.0,
    val acuteDropKg: Double? = null,
    val acuteDropPct: Double? = null,
    /** Heute deutlich leichter als üblich — nach Anteil UND gemessen an der eigenen Streuung. */
    val acuteDrop: Boolean = false,
    /** Gewicht fällt über Wochen schneller, als Leistung und Anpassung es üblicherweise vertragen. */
    val fastLoss: Boolean = false,
    val series: List<WeightPoint> = emptyList(),
)

/**
 * KÖRPERGEWICHT ALS KONTEXT — nicht als Erholungsmarker.
 *
 * Das Gewicht geht bewusst NICHT in den Tageswert ein. Es ist kein validierter Marker der
 * Erholung, und sein Tagesrauschen (Flüssigkeit, Glykogen, Darminhalt: rund ±0,5 kg) würde den
 * Score nur unruhiger machen. Nützlich ist es an drei Stellen:
 *
 *  – RELATIVE LEISTUNG. Watt je Kilogramm entscheiden am Berg; eine gleichbleibende FTP bei
 *    sinkendem Gewicht ist ein Fortschritt, den die absoluten Watt nicht zeigen.
 *  – AKUTER ABFALL. Ein Morgengewicht deutlich unter dem eigenen Mittel ist fast immer
 *    Flüssigkeit und Glykogen, kein Substanzverlust (Cheuvront 2004: das Morgengewicht
 *    schwankt bei ausgeglichenem Haushalt um weniger als 1 %). Das erklärt mitunter einen
 *    erhöhten Ruhepuls oder eine niedrigere HRV am selben Morgen.
 *  – SCHNELLER VERLUST ÜBER WOCHEN. Mehr als rund 0,7 % je Woche geht messbar auf Kosten von
 *    Leistung und fettfreier Masse (Garthe 2011); steigt zugleich die Last und bleibt die
 *    Antwort aus, ist zu geringe Energieverfügbarkeit die naheliegende Erklärung (IOC-Konsens
 *    zu RED-S, Mountjoy 2018).
 *
 * Gerechnet wird nur mit ECHTEN Wiegetagen ([WellnessDay.weighed]). Die Waagen-Synchronisation
 * schreibt an nicht gewogenen Tagen den Vortageswert fort; mitgezählt, wären Trend und
 * Streuung geschönt.
 */
object BodyWeight {

    private fun measured(wellness: List<WellnessDay>, today: LocalDate, wp: ScoringParams.WeightParams): Map<Int, Double> {
        val out = HashMap<Int, Double>()
        wellness.forEach { d ->
            val kg = d.weight ?: return@forEach
            if (!d.weighed || !kg.isFinite() || kg < wp.minKg || kg > wp.maxKg) return@forEach
            val back = Stats.daysBefore(d.date, today) ?: return@forEach
            if (back >= 0) out[back] = kg
        }
        return out
    }

    private fun window(m: Map<Int, Double>, fromBack: Int, days: Int): List<Double> =
        (fromBack until fromBack + days).mapNotNull { m[it] }

    /** Median der Wiegetage im Fenster [fromBack, toBack) — für den Vergleich zweier Zeiträume. */
    fun medianIn(wellness: List<WellnessDay>, today: LocalDate, fromBack: Int, toBack: Int,
                 wp: ScoringParams.WeightParams = ScoringParams.DEFAULT.weight): Double? =
        Stats.median(window(measured(wellness, today, wp), fromBack, toBack - fromBack))

    fun analyze(wellness: List<WellnessDay>, today: LocalDate,
                wp: ScoringParams.WeightParams = ScoringParams.DEFAULT.weight): WeightStatus? {
        val m = measured(wellness, today, wp)
        val latestBack = m.keys.minOrNull() ?: return null
        if (latestBack > wp.maxAgeDays) return null          // zu alt, um etwas über heute zu sagen
        val latest = m.getValue(latestBack)
        val week = window(m, 0, 7)

        // Trend: Ausgleichsgerade über die Wiegetage der letzten Wochen
        val trendPts = (0 until wp.trendDays).mapNotNull { b -> m[b]?.let { -b.toDouble() to it } }
        var kgPerWeek: Double? = null; var pctPerWeek: Double? = null
        var trendClear = false
        if (trendPts.size >= wp.trendMinValues && trendPts.maxOf { it.first } - trendPts.minOf { it.first } >= wp.trendMinSpanDays) {
            val mx = trendPts.map { it.first }.average(); val my = trendPts.map { it.second }.average()
            val sxx = trendPts.sumOf { (it.first - mx) * (it.first - mx) }
            if (sxx > 0 && my > 0) {
                val perDay = trendPts.sumOf { (it.first - mx) * (it.second - my) } / sxx
                kgPerWeek = perDay * 7
                pctPerWeek = kgPerWeek / my * 100
                /* Hebt sich die Steigung vom Rauschen ab? Standardfehler aus den Abweichungen
                   von der Geraden — wenige, weit streuende Wiegetage ergeben leicht eine
                   scheinbar steile Gerade. */
                val sse = trendPts.sumOf { val e = it.second - (my + perDay * (it.first - mx)); e * e }
                val se = kotlin.math.sqrt(sse / (trendPts.size - 2) / sxx)
                trendClear = kotlin.math.abs(perDay) > wp.trendZ * se
            }
        }

        /* Eigene Tagesstreuung: Abweichung jedes Wiegewerts vom Mittel der sieben Tage davor.
           Der heutige Tag bleibt außen vor — ein Ausreißer darf seinen eigenen Maßstab nicht dehnen. */
        fun deviation(back: Int): Double? {
            val kg = m[back] ?: return null
            val prev = window(m, back + 1, 7)
            return if (prev.size >= wp.acuteMinPrev) kg - prev.average() else null
        }
        val devs = (1 until wp.sdDays).mapNotNull { deviation(it) }
        val sd = if (devs.size >= wp.sdMinValues) max(Stats.sampleSd(devs) ?: 0.0, wp.sdFloorKg) else wp.sdDefaultKg

        val todayDev = deviation(0)
        val prevMean = window(m, 1, 7).takeIf { it.isNotEmpty() }?.average()
        val dropKg = todayDev?.let { -it }
        val dropPct = if (dropKg != null && prevMean != null && prevMean > 0) dropKg / prevMean * 100 else null

        val series = (wp.chartDays - 1 downTo 0).map { b ->
            WeightPoint(today.minusDays(b.toLong()).toString(), m[b], window(m, b, 7).takeIf { it.isNotEmpty() }?.average())
        }
        return WeightStatus(
            latestKg = latest, latestDate = today.minusDays(latestBack.toLong()).toString(), ageDays = latestBack,
            referenceKg = if (week.isNotEmpty()) week.average() else latest,
            mean7 = week.takeIf { it.isNotEmpty() }?.average(),
            trendKgPerWeek = kgPerWeek, trendPctPerWeek = pctPerWeek, dailySd = sd,
            acuteDropKg = dropKg, acuteDropPct = dropPct,
            acuteDrop = dropKg != null && dropPct != null && dropPct >= wp.acuteDropPct && dropKg >= wp.acuteDropSd * sd,
            fastLoss = trendClear && pctPerWeek != null && pctPerWeek <= -wp.fastLossPctPerWeek,
            series = series,
        )
    }
}
