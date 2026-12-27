package com.readiness.app.domain

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sqrt

/**
 * RAD-VO2MAX aus Leistung und Herzfrequenz — eine Schätzung, kein Laborwert.
 *
 * Eigenständig neben dem Zustandsscore: nichts hiervon geht in Score, Ampel oder Empfehlung ein.
 *
 *  1. JE FAHRT. Lückenlose 3-min-Fenster mit gleichmäßiger Leistung und einer HF ab 70 % der HFmax.
 *     VO2 folgt aus der Leistung: (12,35 · W + 300) / kg. Durch die Punkte (HF | VO2) und den
 *     Ruhepunkt (45/min | 3,5) läuft eine Gerade nach kleinsten Quadraten; ihr Wert bei HFmax ist der
 *     Rohwert der Fahrt. Eine freie Regression je Fahrt braucht mehrere deutlich verschiedene
 *     HF-Stufen, die gleichmäßige Fahrten nicht haben — der Ruhepunkt ersetzt sie.
 *  2. ÜBER FAHRTEN. Eine einzelne Fahrt streut um rund ±3 (Tagesform, Hitze, Koffein). Der gezeigte
 *     Stand ist deshalb ein Mittel mit zeitlich abklingendem Gewicht.
 *  3. ANZEIGE. Geeicht am Rechenverfahren von Garmin/Firstbeat, verglichen bei gleicher HFmax und
 *     gleichem Gewicht. Gerechnet wird mit den Angaben aus intervals.icu — eine falsche HFmax im
 *     Garmin-Profil geht damit weder in die Eichung noch in die Anzeige ein.
 *
 * Referenzfassung und Kalibrierung: tools/vo2max, Herkunft jedes Parameters: docs/VO2MAX.md.
 */
object CyclingVo2max {

    /** Stand des Verfahrens. Jede Änderung an Rechnung oder Parametern erhöht ihn: alle Fahrten werden dann neu ausgewertet. */
    const val VERSION = 1

    // Fenster je Fahrt (Sekunden)
    const val WINDOW_S = 180
    const val STEP_S = 15
    /** Fahrtbeginn: Herzfrequenz und VO2 laufen der Leistung noch nach. */
    const val SKIP_S = 180
    /** Glättung der Leistung für die Prüfung der Gleichmäßigkeit; HF als Mittel am Fensterende. */
    const val SMOOTH_S = 30
    const val HR_TAIL_S = 60
    /** So lange gilt ein Messwert, wenn die nächste Sekunde fehlt; danach ist es eine Lücke. */
    const val MAX_FILL_S = 5
    const val MAX_LEN_S = 24 * 3600

    // Gültige Messwerte und Fensterbedingungen
    const val MAX_W = 2000.0
    const val MIN_HR = 30.0
    const val MAX_HR = 240.0
    const val MIN_POWER_W = 60.0
    /** Größte Streuung der geglätteten Leistung und größter Unterschied der Fensterhälften, als Anteil des Mittels. */
    const val MAX_VARIATION = 0.10
    const val MIN_HR_SHARE = 0.70

    // Ruhepunkt der Geraden
    const val HR_REST = 45.0
    const val VO2_REST = 3.5

    // Verlauf über Fahrten
    /** So viele Fenster (rund 8 Minuten gleichmäßiges Fahren) geben einer Fahrt volles Gewicht. */
    const val FULL_WINDOWS = 20
    const val TAU_DAYS = 14.0
    /** Summe der abgeklungenen Gewichte: ab hier wird ein Stand gezeigt … */
    const val MIN_MASS = 2.0
    /** … und ab hier gilt er als gut gestützt. */
    const val GOOD_MASS = 4.0
    /** Draußen über dieser Temperatur wird nicht gewertet: Hitze hebt die Herzfrequenz, der Wert fiele zu niedrig aus. */
    const val HOT_C = 25.0

    // Eichung der Anzeige; wirkt erst beim Zeigen, gespeichert sind Rohwerte
    const val OFFSET = 11.8
    const val SLOPE = 0.83

    // Prüfung der HFmax am höchsten Puls
    /** Der höchste Puls ist ein Mittel über so viele Sekunden: ein einzelner falscher Schlag zählt nicht. */
    const val PEAK_S = 10
    /** Springt der Puls in dieser Zeit davor um mehr als [PEAK_MAX_STEP] je Sekunde, ist es eine Störung und keine Belastung. */
    const val PEAK_BACK_S = 60
    const val PEAK_MAX_STEP = 5.0
    /** Ab so vielen Schlägen über der HFmax bittet die App um Prüfung: zwei Schläge machen in der Anzeige bis zu 0,8 aus. */
    const val PEAK_TOLERANCE = 2

    /** Rückblick der Trendangabe und kleinste Änderung, die sich vom Rauschen abhebt. */
    const val TREND_DAYS = 28L
    const val TREND_MIN = 1.0

    /** So weit zurück wertet die App beim ersten Start aus, und so lang ist der gezeigte Verlauf. */
    const val HISTORY_DAYS = 365L

    /** Rohwert einer Fahrt, Zahl der genutzten Fenster und deren mittlere HF als Anteil der HFmax. */
    data class Ride(val raw: Double, val windows: Int, val hrShare: Double)

    /** Gewicht einer Fahrt im Verlauf: Anteil der vollen nutzbaren Zeit. */
    fun weightOf(windows: Int): Double = min(windows, FULL_WINDOWS) / FULL_WINDOWS.toDouble()

    fun toScale(raw: Double): Double = OFFSET + SLOPE * raw

    fun vo2(watts: Double, kg: Double): Double = (12.35 * watts + 300.0) / kg

    fun isHot(indoor: Boolean, averageTemp: Double?): Boolean = !indoor && averageTemp != null && averageTemp > HOT_C

    // ---------------------------------------------------------------- je Fahrt

    /**
     * Messwerte auf ein Sekundenraster legen. Ein Wert gilt bis zum nächsten Zeitstempel, höchstens
     * [MAX_FILL_S] Sekunden; alles andere bleibt NaN. So läuft kein Fenster über eine Pause hinweg.
     */
    fun toSeconds(time: List<Double?>, values: List<Double?>): DoubleArray {
        val keep = IntArray(time.size); var k = 0; var last = Double.NEGATIVE_INFINITY
        for (i in time.indices) {
            val t = time[i] ?: continue
            if (t.isFinite() && t > last) { keep[k++] = i; last = t }
        }
        if (k == 0) return DoubleArray(0)
        val t0 = time[keep[0]]!!
        val n = min(last - t0 + 1, MAX_LEN_S.toDouble()).toInt()
        val out = DoubleArray(n) { Double.NaN }
        for (j in 0 until k) {
            val v = values.getOrNull(keep[j]) ?: continue
            val a = (time[keep[j]]!! - t0).toInt()
            val next = if (j + 1 < k) (time[keep[j + 1]]!! - t0).toInt() else a + 1
            for (s in a until min(min(next, a + MAX_FILL_S), n)) out[s] = v
        }
        return out
    }

    /** @return null, wenn die Fahrt keinen verwertbaren Abschnitt enthält */
    fun estimate(time: List<Double?>, watts: List<Double?>, heartRate: List<Double?>, hrMax: Double, kg: Double): Ride? =
        estimate(toSeconds(time, watts), toSeconds(time, heartRate), hrMax, kg)

    /** @param p Leistung und @param hr Herzfrequenz im Sekundenraster, NaN = kein Messwert */
    fun estimate(p: DoubleArray, hr: DoubleArray, hrMax: Double, kg: Double): Ride? {
        val n = min(p.size, hr.size)
        if (n < SKIP_S + WINDOW_S) return null
        // Summenfelder: jedes Fenstermittel ist danach eine Differenz
        val bad = IntArray(n + 1); val cp = DoubleArray(n + 1); val ch = DoubleArray(n + 1)
        for (i in 0 until n) {
            val okP = p[i] >= 0 && p[i] <= MAX_W          // NaN fällt durch beide Vergleiche
            val okH = hr[i] >= MIN_HR && hr[i] <= MAX_HR
            bad[i + 1] = bad[i] + if (okP && okH) 0 else 1
            cp[i + 1] = cp[i] + if (okP) p[i] else 0.0
            ch[i + 1] = ch[i] + if (okH) hr[i] else 0.0
        }
        var sxy = 0.0; var sxx = 0.0; var sumHr = 0.0; var count = 0
        val half = WINDOW_S / 2
        var s = SKIP_S
        while (s + WINDOW_S <= n) {
            val a = s; val e = s + WINDOW_S
            s += STEP_S
            if (bad[e] - bad[a] > 0) continue
            val mean = (cp[e] - cp[a]) / WINDOW_S
            if (mean <= MIN_POWER_W) continue
            val limit = MAX_VARIATION * mean
            if (abs((cp[e] - cp[a + half]) - (cp[a + half] - cp[a])) / half > limit) continue
            if (smoothedSd(cp, a, e) > limit) continue
            val h = (ch[e] - ch[e - HR_TAIL_S]) / HR_TAIL_S
            if (h < MIN_HR_SHARE * hrMax || h > hrMax) continue
            val x = h - HR_REST; val y = vo2(mean, kg) - VO2_REST
            sxy += x * y; sxx += x * x; sumHr += h; count++
        }
        if (count == 0) return null
        return Ride(VO2_REST + sxy / sxx * (hrMax - HR_REST), count, sumHr / count / hrMax)
    }

    /** Rohwert für eine andere HFmax: dieselbe Gerade, nur bis zu einem anderen Ende verlängert. */
    fun atHrMax(raw: Double, from: Double, to: Double): Double =
        VO2_REST + (raw - VO2_REST) * (to - HR_REST) / (from - HR_REST)

    /**
     * Höchster belastbarer Puls: größtes Mittel über [PEAK_S] Sekunden ohne Lücke und ohne Sprung. Echte Belastung
     * hebt den Puls um höchstens wenige Schläge je Sekunde, ein verrutschter Gurt oder ein Handgelenksensor springt.
     * @return null, wenn es keinen solchen Abschnitt gibt
     */
    fun peakHr(time: List<Double?>, heartRate: List<Double?>): Double? = peakHr(toSeconds(time, heartRate))

    /** @param hr Herzfrequenz im Sekundenraster, NaN = kein Messwert */
    fun peakHr(hr: DoubleArray): Double? {
        val sum = DoubleArray(hr.size + 1); val jumps = IntArray(hr.size + 1); var last = Double.NaN; var best = 0.0
        for (i in hr.indices) {
            val h = if (hr[i] >= MIN_HR && hr[i] <= MAX_HR) hr[i] else Double.NaN
            jumps[i + 1] = jumps[i] + if (abs(h - last) <= PEAK_MAX_STEP) 0 else 1      // auch eine Lücke zählt: NaN fällt durch
            sum[i + 1] = sum[i] + if (h.isNaN()) 0.0 else h
            last = h
        }
        for (e in PEAK_BACK_S + PEAK_S..hr.size)
            if (jumps[e] == jumps[e - PEAK_BACK_S - PEAK_S]) best = maxOf(best, (sum[e] - sum[e - PEAK_S]) / PEAK_S)
        return best.takeIf { it > 0 }
    }

    /** Streuung der 30-s-Mittel, die ganz im Fenster liegen. Rohe Sekundenwerte schwanken draußen immer stärker als 10 %. */
    private fun smoothedSd(cp: DoubleArray, from: Int, to: Int): Double {
        var sum = 0.0; var sq = 0.0; var m = 0
        for (i in from + SMOOTH_S..to) {
            val v = (cp[i] - cp[i - SMOOTH_S]) / SMOOTH_S
            sum += v; sq += v * v; m++
        }
        val mean = sum / m
        return sqrt((sq / m - mean * mean).coerceAtLeast(0.0))
    }

    // ---------------------------------------------------------------- über Fahrten

    data class Point(val day: Long, val raw: Double, val weight: Double)

    /** @param value angezeigter Stand nach der Fahrt, @param mass Summe der abgeklungenen Gewichte */
    data class Level(val day: Long, val value: Double, val mass: Double)

    /**
     * Gezeigter Verlauf aus zeitlich aufsteigenden Fahrten. Stände mit zu wenig Gewicht (Anfang, erste
     * Fahrt nach langer Pause) fehlen: bis genug zusammenkommt, bleibt der letzte Stand stehen.
     */
    fun history(rides: List<Point>): List<Level> {
        val out = ArrayList<Level>(); var num = 0.0; var den = 0.0
        rides.forEachIndexed { i, r ->
            val k = if (i == 0) 1.0 else exp(-(r.day - rides[i - 1].day) / TAU_DAYS)
            num = num * k + r.weight * r.raw
            den = den * k + r.weight
            if (den >= MIN_MASS) out += Level(r.day, toScale(num / den), den)
        }
        return out
    }

    enum class Quality { GOOD, FAIR, LOW }

    /** Güte einer Einzelfahrt nach ihrer nutzbaren Zeit. */
    fun rideQuality(windows: Int): Quality = when {
        windows >= FULL_WINDOWS -> Quality.GOOD
        windows * 2 >= FULL_WINDOWS -> Quality.FAIR
        else -> Quality.LOW
    }

    /** Güte des Stands HEUTE: das Gewicht klingt ohne neue Fahrten weiter ab, der Stand altert damit von selbst. */
    fun levelQuality(level: Level, today: LocalDate): Quality {
        val mass = level.mass * exp(-(today.toEpochDay() - level.day).coerceAtLeast(0) / TAU_DAYS)
        return when { mass >= GOOD_MASS -> Quality.GOOD; mass >= MIN_MASS -> Quality.FAIR; else -> Quality.LOW }
    }

    /**
     * Veränderung gegenüber dem Stand vor [TREND_DAYS] Tagen. Null, wenn seither keine neue Fahrt
     * eingegangen ist oder der Vergleichsstand selbst schon älter als weitere [TREND_DAYS] Tage war.
     */
    fun trend(levels: List<Level>, today: LocalDate): Double? {
        val now = levels.lastOrNull() ?: return null
        val then = today.toEpochDay() - TREND_DAYS
        if (now.day <= then) return null
        val before = levels.lastOrNull { it.day <= then && then - it.day <= TREND_DAYS } ?: return null
        return now.value - before.value
    }

    /**
     * Verlauf aus allen Fahrten, gleich in welcher Reihenfolge sie ausgewertet wurden.
     *
     * EINE HFMAX FÜR DEN GANZEN VERLAUF. Körperlich ändert sie sich kaum, im Alter um etwa 0,7 Schläge im Jahr. Eine
     * neue Angabe in intervals.icu ist also eine bessere Messung und keine Trainingswirkung. Sie gilt deshalb auch
     * für die früheren Fahrten; sonst stünde am Tag der Änderung ein Sprung, den es nie gab.
     *
     * @param hrMax geltende HFmax, ohne Angabe die der jüngsten Fahrt
     */
    fun result(rides: Collection<Vo2maxRide>, complete: Boolean, open: Int, hrMax: Double? = null): Vo2maxResult {
        val sorted = rides.sortedBy { it.start }
        val now = hrMax ?: sorted.lastOrNull { it.hrMax != null }?.hrMax
        val same = sorted.map { r ->
            if (now == null || r.raw == null || r.hrMax == null || r.hrMax == now) r else r.copy(raw = atHrMax(r.raw, r.hrMax, now))
        }
        val used = same.mapNotNull { r ->
            if (r.status == Vo2maxStatus.USED && r.raw != null) Point(r.day, r.raw, weightOf(r.windows)) else null
        }
        return Vo2maxResult(same, history(used), complete, open, now)
    }
}

/** Was aus einer Radfahrt geworden ist. Alles außer [USED] trägt nichts zum Verlauf bei. */
enum class Vo2maxStatus {
    USED,
    /** Draußen über [CyclingVo2max.HOT_C]. */
    HOT,
    /** Kein gleichmäßiger 3-min-Abschnitt bei ausreichender Herzfrequenz. */
    NO_STEADY,
    NO_POWER, NO_HR, NO_WEIGHT, NO_MAX_HR,
    /** Über Strava zu intervals.icu gekommen: die API gibt keine Werte heraus. */
    STRAVA,
    /** Zu dieser Fahrt gibt es bei intervals.icu keine Sekundendaten. */
    NO_STREAM,
}

/**
 * @param start Beginn in Ortszeit („2026-07-27T09:30:00“)
 * @param raw Rohwert, nur bei [Vo2maxStatus.USED]
 * @param kg Gewicht und @param hrMax HFmax zum Datum der Fahrt, mit denen sie ausgewertet wurde
 * @param topHr höchster Puls der Fahrt, soweit belastbar
 */
data class Vo2maxRide(val start: String, val status: Vo2maxStatus, val raw: Double? = null, val windows: Int = 0,
                      val kg: Double? = null, val hrMax: Double? = null, val topHr: Double? = null) {
    val date: String get() = start.take(10)
    val day: Long get() = LocalDate.parse(date).toEpochDay()
}

/**
 * @param rides alle bekannten Fahrten, älteste zuerst
 * @param complete die letzten zwölf Monate sind einmal vollständig ausgewertet
 * @param open bekannte, noch nicht ausgewertete Fahrten
 * @param hrMax HFmax, auf die der ganze Verlauf gerechnet ist
 */
data class Vo2maxResult(val rides: List<Vo2maxRide>, val levels: List<CyclingVo2max.Level>,
                        val complete: Boolean, val open: Int, val hrMax: Double? = null)
