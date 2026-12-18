package com.readiness.app.domain

/**
 * BEFINDEN IM VERLAUF: welche Angaben bleiben über Tage oder Wochen auffällig?
 *
 * Grundlage:
 *  – Subjektive Angaben reagieren auf Belastung empfindlicher als objektive Marker, und zwar vor
 *    allem über mehrere Tage gesehen (Saw, Main & Gastin 2016).
 *  – Anhaltende Erschöpfung und Stimmungs- bzw. Motivationseinbrüche über Wochen sind Kernzeichen
 *    funktioneller und nicht-funktioneller Überlastung (Meeusen et al. 2013, ECSS/ACSM-Konsens).
 *  – Gelesen wird gegen die EIGENE Basis: wer immer „normal“ angibt, hat an „normal“-Tagen keinen
 *    Befund; wer meist „müde“ angibt, bekommt erst bei mehr als üblich einen Hinweis.
 *
 * Skala aller Items: 1 = bestens … 4 = schlecht (wie in intervals.icu).
 */
enum class SubjectiveItem { FATIGUE, SORENESS, STRESS, MOOD, MOTIVATION, INJURY }

enum class SubjectiveFindingCode {
    /** An den meisten der letzten 7 Tage hoch. */
    PERSISTENT,
    /** Wochenmittel deutlich über der eigenen Basis. */
    ABOVE_USUAL,
    /** An den meisten der letzten 14 Tage hoch — über zwei Wochen. */
    LONG_TERM,
    /** Müdigkeit auffällig, obwohl die Trainingslast es nicht erklärt (Form nicht negativ). */
    FATIGUE_WITHOUT_LOAD,
    /** Stress und Müdigkeit gleichzeitig auffällig. */
    STRESS_AND_FATIGUE,
    /** Stimmung und Motivation gleichzeitig auffällig. */
    MOOD_AND_MOTIVATION,
    /** Beschwerden an mehreren Einträgen in Folge. */
    INJURY_ONGOING,
}

data class SubjectiveFinding(val code: SubjectiveFindingCode, val item: SubjectiveItem? = null,
                             val highDays: Int = 0, val ofDays: Int = 0, val weekMean: Double? = null, val baseMean: Double? = null)

/** Wochenmittel gegen Basis je Item; null, wo die Einträge nicht reichen. */
data class SubjectiveItemTrend(val item: SubjectiveItem, val weekMean: Double?, val baseMean: Double?,
                               val weekN: Int, val baseN: Int)

data class SubjectiveTrend(
    val items: List<SubjectiveItemTrend>,
    val findings: List<SubjectiveFinding>,
    /** Tage mit Eintrag in den letzten 28 Tagen — Hinweis auf die Regelmäßigkeit. */
    val entries28: Int,
    /** Raster für die Anzeige: je Item 28 Tage, ältester zuerst, letzter Wert = heute; null = kein Eintrag. */
    val grid: Map<SubjectiveItem, List<Double?>> = emptyMap(),
)

object SubjectiveTrends {

    fun value(e: SubjectiveEntry?, item: SubjectiveItem): Double? = when (item) {
        SubjectiveItem.FATIGUE -> e?.fatigue
        SubjectiveItem.SORENESS -> e?.soreness
        SubjectiveItem.STRESS -> e?.stress
        SubjectiveItem.MOOD -> e?.mood
        SubjectiveItem.MOTIVATION -> e?.motivation
        SubjectiveItem.INJURY -> e?.injury
    }?.takeIf { it.isFinite() && it >= 1 }

    fun analyze(wellness: List<WellnessDay>, today: java.time.LocalDate, tsbPct: Double?,
                p: ScoringParams = ScoringParams.DEFAULT): SubjectiveTrend {
        val sp = p.subjective
        /** Tage zurück (0 = heute) → Eintrag. */
        val byAgo = wellness.mapNotNull { w ->
            val ago = Stats.daysBefore(w.date, today) ?: return@mapNotNull null
            if (ago < 0 || w.subjective == null || !w.subjective.hasAny) null else ago to w.subjective
        }.toMap()

        fun series(item: SubjectiveItem, from: Int, to: Int) =
            (from until to).mapNotNull { ago -> value(byAgo[ago], item)?.let { ago to it } }

        val trends = SubjectiveItem.entries.map { item ->
            val wk = series(item, 0, sp.trendWeekDays).map { it.second }
            val base = series(item, sp.trendWeekDays, sp.trendWeekDays + sp.trendBaseDays).map { it.second }
            SubjectiveItemTrend(item, wk.takeIf { it.isNotEmpty() }?.average(), base.takeIf { it.isNotEmpty() }?.average(), wk.size, base.size)
        }

        val findings = mutableListOf<SubjectiveFinding>()
        val flagged = HashSet<SubjectiveItem>()
        for (item in SubjectiveItem.entries) {
            if (item == SubjectiveItem.INJURY) continue
            val wk = series(item, 0, 7)
            val two = series(item, 0, 14)
            val longHigh = two.count { it.second >= sp.highLevel }
            val weekHigh = wk.count { it.second >= sp.highLevel }
            when {
                two.size >= 10 && longHigh >= sp.longDays -> {
                    findings += SubjectiveFinding(SubjectiveFindingCode.LONG_TERM, item, longHigh, two.size); flagged += item
                }
                wk.size >= 5 && weekHigh >= sp.persistentDays -> {
                    findings += SubjectiveFinding(SubjectiveFindingCode.PERSISTENT, item, weekHigh, wk.size); flagged += item
                }
                else -> {
                    val t = trends.first { it.item == item }
                    val base = series(item, sp.trendWeekDays, sp.trendWeekDays + sp.trendBaseDays).map { it.second }
                    val sd = Stats.sampleSd(base) ?: 0.0
                    val shift = maxOf(sp.trendShiftMin, sp.trendShiftSd * sd)
                    if (t.weekN >= sp.trendMinWeek && t.baseN >= sp.trendMinBase &&
                        t.weekMean != null && t.baseMean != null && t.weekMean - t.baseMean >= shift) {
                        findings += SubjectiveFinding(SubjectiveFindingCode.ABOVE_USUAL, item, weekHigh, wk.size, t.weekMean, t.baseMean)
                        flagged += item
                    }
                }
            }
        }

        // Beschwerden: an mindestens 3 Einträgen in Folge mindestens „leicht“
        run {
            val inj = series(SubjectiveItem.INJURY, 0, 14).sortedBy { it.first }
            var streak = 0
            for ((_, v) in inj) { if (v >= 2) streak++ else break }
            if (streak >= 3) findings += SubjectiveFinding(SubjectiveFindingCode.INJURY_ONGOING, SubjectiveItem.INJURY, streak, inj.size)
        }

        // Kombinationen: sie sagen mehr als die Einzelbefunde und stehen deshalb vorn
        val combos = mutableListOf<SubjectiveFinding>()
        if (SubjectiveItem.MOOD in flagged && SubjectiveItem.MOTIVATION in flagged)
            combos += SubjectiveFinding(SubjectiveFindingCode.MOOD_AND_MOTIVATION)
        if (SubjectiveItem.STRESS in flagged && SubjectiveItem.FATIGUE in flagged)
            combos += SubjectiveFinding(SubjectiveFindingCode.STRESS_AND_FATIGUE)
        if (SubjectiveItem.FATIGUE in flagged && tsbPct != null && tsbPct >= 0)
            combos += SubjectiveFinding(SubjectiveFindingCode.FATIGUE_WITHOUT_LOAD, SubjectiveItem.FATIGUE)

        val entries28 = byAgo.keys.count { it in 0 until 28 }
        val grid = SubjectiveItem.entries.associateWith { item -> (27 downTo 0).map { ago -> value(byAgo[ago], item) } }
        return SubjectiveTrend(trends, combos + findings.sortedBy { it.code.ordinal }, entries28, grid)
    }
}
