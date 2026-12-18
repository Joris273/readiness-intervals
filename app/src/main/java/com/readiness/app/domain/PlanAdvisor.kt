package com.readiness.app.domain

/**
 * PASST DIE GEPLANTE EINHEIT ZUM HEUTIGEN ZUSTAND?
 *
 * Grundlage sind Studien zum HRV-gesteuerten Training: mittlere und hohe Intensität nur, wenn
 * die Erholungslage im eigenen Normalbereich liegt, sonst locker (Kiviniemi 2007, Vesterinen
 * 2016, Javaloyes 2019). Die Evidenz ist mäßig — Javaloyes 2020 fand keinen Unterschied zur
 * festen Periodisierung. Deshalb ist das Ergebnis ein HINWEIS mit Begründung und Alternative;
 * die Entscheidung bleibt beim Athleten, der Kalender wird nie verändert.
 *
 * Die geplante Einheit wird nach DENSELBEN Regeln eingeordnet wie eine gefahrene
 * ([LoadHistoryAnalyzer]): Zonenzeiten mit Mindestdauer und Anteil, Kraftausdauer bei ≥ 85 % FTP
 * und ≤ 70 rpm, großer Umfangstag ab dem Doppelten der CTL.
 */
enum class PlanFit { FITS, ADAPT, NOT_ADVISED, DONE }

enum class PlanReason {
    /** Ampel grün: die Einheit passt. */
    READY,
    /** Lockere Einheit: passt bei grüner und gelber Ampel. */
    EASY_OK,
    /** Ampel gelb: heute keine Intensität. */
    LOW_READINESS,
    /** Ampel gelb, weil der Qualitätsblock voll ist. */
    QUALITY_BLOCK_END,
    /** Ampel rot. */
    RED_DAY,
    /** Gestern derselbe Reiz — ein ergänzender wäre sinnvoller. */
    SAME_STIMULUS,
    /** Gestern schon ein großer Umfangstag. */
    BIG_YESTERDAY,
    /** Großer Umfang bei gelber Ampel. */
    LONG_ON_AMBER,
    /** Ohne Morgenwerte keine Aussage über Intensität. */
    NO_MORNING_DATA,
    /** Schon gefahren. */
    DONE,
}

enum class PlanAlternative { NONE, EASY_SAME_DURATION, SHORTEN_EASY, REST_OR_EASY, COMPLEMENT }

/**
 * @param stimulus Reiztyp der geplanten Einheit; NONE = locker
 * @param complement bei [PlanReason.SAME_STIMULUS]: der ergänzende Reiz
 */
data class PlanAdvice(
    val workout: PlannedWorkout,
    val stimulus: StimulusType,
    val quality: Boolean,
    val torque: Boolean,
    val big: Boolean,
    val fit: PlanFit,
    val reason: PlanReason,
    val alternative: PlanAlternative,
    val complement: StimulusType? = null,
)

object PlanAdvisor {

    data class Kind(val stimulus: StimulusType, val quality: Boolean, val torque: Boolean, val big: Boolean)

    /** Einordnung nach den Regeln für gefahrene Einheiten (siehe [LoadHistoryAnalyzer]). */
    fun classify(w: PlannedWorkout, ctl: Double?, p: ScoringParams = ScoringParams.DEFAULT): Kind {
        val lp = p.load
        val z = w.zoneSeconds
        val total = (z.values.sum().takeIf { it > 0 } ?: w.movingSec.toInt()).toDouble()
        val z4 = (z[4] ?: 0).toDouble()
        val z5 = ((z[5] ?: 0) + (z[6] ?: 0) + (z[7] ?: 0)).toDouble()
        val z6 = ((z[6] ?: 0) + (z[7] ?: 0)).toDouble()
        fun rule(secs: Double, min: Int, share: Double, abs: Int) =
            secs >= abs || (secs >= min && total > 0 && secs / total >= share)
        val torque = w.torqueSec >= lp.torqueMinSec
        val quality = rule(z5, 360, 0.05, 900) || rule(z6, 180, 0.025, 480) || rule(z4, 1200, 0.15, 2700) || torque
        val ctlSafe = if (ctl != null && ctl > 0) ctl else lp.ctlFallback
        val big = w.load >= lp.bigShareCtl * ctlSafe
        val stimulus = if (!quality) (if (big) StimulusType.VOLUME else StimulusType.NONE) else {
            val vo2 = z5 / 900.0; val thr = (z4 + w.torqueSec) / 2400.0
            when {
                vo2 >= 1.5 * thr -> StimulusType.VO2MAX
                thr >= 1.5 * vo2 -> StimulusType.THRESHOLD
                else -> StimulusType.MIXED
            }
        }
        return Kind(stimulus, quality, torque, big)
    }

    fun advise(plan: PlannedWorkout?, reco: Recommendation, lh: LoadHistory, ctl: Double?,
               p: ScoringParams = ScoringParams.DEFAULT): PlanAdvice? {
        if (plan == null) return null
        val k = classify(plan, ctl, p)
        fun out(fit: PlanFit, reason: PlanReason, alt: PlanAlternative, complement: StimulusType? = null) =
            PlanAdvice(plan, k.stimulus, k.quality, k.torque, k.big, fit, reason, alt, complement)
        if (plan.done) return out(PlanFit.DONE, PlanReason.DONE, PlanAlternative.NONE)
        val m = reco.morning
        val blockEnd = reco.notes.any { it.code == NoteCode.QUALITY_STREAK_END }
        return when {
            k.quality -> when (m) {
                Verdict.RED -> out(PlanFit.NOT_ADVISED, PlanReason.RED_DAY, PlanAlternative.REST_OR_EASY)
                Verdict.AMBER -> out(PlanFit.NOT_ADVISED,
                    if (blockEnd) PlanReason.QUALITY_BLOCK_END else PlanReason.LOW_READINESS, PlanAlternative.EASY_SAME_DURATION)
                Verdict.GREEN -> {
                    val same = lh.hardYesterday && k.stimulus == lh.yesterdayType &&
                        (k.stimulus == StimulusType.VO2MAX || k.stimulus == StimulusType.THRESHOLD)
                    if (same) out(PlanFit.ADAPT, PlanReason.SAME_STIMULUS, PlanAlternative.COMPLEMENT,
                        if (k.stimulus == StimulusType.VO2MAX) StimulusType.THRESHOLD else StimulusType.VO2MAX)
                    else out(PlanFit.FITS, PlanReason.READY, PlanAlternative.NONE)
                }
                else -> out(PlanFit.ADAPT, PlanReason.NO_MORNING_DATA, PlanAlternative.EASY_SAME_DURATION)
            }
            k.big -> when (m) {
                Verdict.RED -> out(PlanFit.NOT_ADVISED, PlanReason.RED_DAY, PlanAlternative.REST_OR_EASY)
                Verdict.AMBER -> out(PlanFit.ADAPT, PlanReason.LONG_ON_AMBER, PlanAlternative.SHORTEN_EASY)
                Verdict.GREEN -> if (lh.bigYesterday) out(PlanFit.ADAPT, PlanReason.BIG_YESTERDAY, PlanAlternative.SHORTEN_EASY)
                    else out(PlanFit.FITS, PlanReason.READY, PlanAlternative.NONE)
                else -> out(PlanFit.ADAPT, PlanReason.NO_MORNING_DATA, PlanAlternative.SHORTEN_EASY)
            }
            else -> when (m) {
                Verdict.RED -> out(PlanFit.ADAPT, PlanReason.RED_DAY, PlanAlternative.REST_OR_EASY)
                else -> out(PlanFit.FITS, PlanReason.EASY_OK, PlanAlternative.NONE)
            }
        }
    }
}
