package com.readiness.app.domain

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Teilscores und Gesamtbewertung.
 *
 * Gewichtung (siehe [ScoringParams.Weights]): HRV 30 %, Form 22 %, Schlaf 22 %, Befinden
 * 16 %, Ruhepuls 10 %. Fehlende Komponenten fallen heraus und die Gewichte werden neu
 * normiert. Die Ruhepuls-Gewichtung ist bewusst niedrig: HRV und Ruhepuls sind beide autonome
 * Marker und teilredundant, der Ruhepuls ist dabei der langsamere und verrauschtere.
 *
 * Liefert ausschließlich Entscheidungen und Kennzahlen; alle Texte baut der SnapshotMapper.
 */
object ScoreEngine {

    /** Ungültige Einzelwerte dürfen nicht in den Score wandern — sie gelten als „nicht gemessen". */
    private fun num(v: Double?): Double? =
        if (v == null || v.isNaN() || v.isInfinite()) null else v

    /**
     * Form relativ zur Fitness (TSB % der CTL), stetig und stückweise linear:
     * 100 ab +5 %, 85 bei −10 %, 50 bei −30 %, Boden 15 ab etwa −53 %.
     *
     * Sehr hohe Form (über +25 %) wird NICHT mehr abgewertet: wer eine Woche pausiert hat, ist
     * maximal erholt. Dass dabei Fitness verloren geht, ist eine Aussage über den Formaufbau,
     * nicht über die Bereitschaft von heute — dafür gibt es den Hinweis FORM_VERY_HIGH.
     */
    fun scoreForm(pct: Double?): Int? {
        val v = num(pct) ?: return null
        val s = when {
            v >= 5 -> 100.0
            v >= -10 -> 85 + (v + 10)
            v >= -30 -> 50 + (v + 30) * 1.75
            else -> max(15.0, 50 + (v + 30) * 1.5)
        }
        return s.roundToInt()
    }

    /**
     * HRV-Tageswert in SD-Einheiten gegenüber der langen Basis (Ln-rMSSD).
     *
     * 100 bis zur unteren Bandkante (−0,5 SD), dann linear bis 15 bei −3 SD. Werte
     * OBERHALB des Bandes werden hier nicht abgewertet — ob ein hoher Wert verdächtig ist,
     * entscheidet der Kontext (Überaktivität unter Last, Ausreißer), nicht die Zahl allein.
     */
    fun scoreHrv(z: Double?): Int? = num(z)?.let { zScore(it) }

    /**
     * 7-Tage-Mittel der Ln-rMSSD gegen die Basis, in SD der Tageswerte. Das Mittel streut
     * viel weniger als ein Einzelwert, deshalb eine eigene, steilere Skala (siehe
     * [ScoringParams.HrvParams.trendScoreFullSd]): −0,75 SD sind beim Tageswert Rauschen, beim
     * Wochenmittel die Handlungsschwelle.
     */
    fun scoreHrvTrend(trendZ: Double?, p: ScoringParams = ScoringParams.DEFAULT): Int? {
        val z = num(trendZ) ?: return null
        val hp = p.hrv
        if (z >= -hp.trendScoreFullSd) return 100
        val perSd = (100 - hp.trendScoreAtThreshold) / (hp.trendSd - hp.trendScoreFullSd)
        return max(15.0, 100 - (-hp.trendScoreFullSd - z) * perSd).roundToInt()
    }

    /** Abweichung in SD-Einheiten auf 100…15: 100 bis −0,5 SD, dann linear bis 15 bei −3 SD. */
    private fun zScore(z: Double): Int = if (z >= -0.5) 100 else max(15.0, 100 - (-0.5 - z) * 34).roundToInt()

    /**
     * Schlafdauer nach dem DEFIZIT gegenüber dem Bedarf in Stunden, stückweise linear:
     * kein Defizit 100, −1 h 80, −2 h 50, −3 h 25, Boden 10 ab −4 h.
     *
     * Die frühere Quote Dauer/Bedarf war zu mild: 5,5 h bei 7,5 h Bedarf ergaben noch 73
     * Punkte, obwohl zwei fehlende Stunden Leistung und Erholung messbar kosten. Die
     * Zusatzstrafe für „über eine Stunde unter dem Wochenschnitt" entfällt — sie zählte
     * dieselbe kurze Nacht ein zweites Mal.
     */
    fun scoreSleepDeficit(deficitH: Double): Int {
        val d = deficitH
        val s = when {
            d <= 0 -> 100.0
            d <= 1 -> 100 - 20 * d
            d <= 2 -> 80 - 30 * (d - 1)
            d <= 3 -> 50 - 25 * (d - 2)
            else -> max(10.0, 25 - 15 * (d - 3))
        }
        return s.roundToInt()
    }

    /**
     * Schlaf aus zwei Quellen, beide INDIVIDUELL bewertet:
     *  – Dauer (Nacht + Nap) gegen den Bedarf,
     *  – Garmin-Schlafscore gegen die eigene Verteilung (z), ohne Historie roh.
     * Liegen beide vor, trägt die Dauer [ScoringParams.SleepParams.durationShare] (70 %): der
     * Schlafscore der Uhr enthält die Dauer und die nächtliche HRV bereits und korrelierte an
     * echten Daten mit r = 0,63 mit der HRV — je zur Hälfte gewichtet zählte dieselbe Nacht
     * ein drittes Mal. Ein absolut sehr schlechter Schlafscore deckelt trotzdem — Gewöhnung an
     * schlechten Schlaf macht ihn nicht erholsam.
     */
    fun scoreSleep(sleepScore: Double?, scoreZ: Double?, durationH: Double?, avgH: Double?, need: Double?,
                   p: ScoringParams = ScoringParams.DEFAULT): Int? {
        val sc = num(sleepScore)
        val fromScore: Int? = sc?.let { raw -> num(scoreZ)?.let { zScore(it) } ?: raw.roundToInt().coerceIn(0, 100) }
        val dur = num(durationH)
        val fromDuration: Int? = dur?.let { d ->
            val target = num(need) ?: num(avgH) ?: p.sleep.defaultTargetH
            scoreSleepDeficit(target - d)
        }
        var s = when {
            fromScore != null && fromDuration != null ->
                (p.sleep.durationShare * fromDuration + (1 - p.sleep.durationShare) * fromScore).roundToInt()
            else -> fromScore ?: fromDuration ?: return null
        }
        if (sc != null && sc < p.sleep.scoreAbsoluteFloor) s = min(s, p.sleep.scoreAbsoluteFloor)
        return s
    }

    /**
     * Ruhepuls: mit ausreichender Historie gegen die eigene Streuung (100 bis +0,5 SD,
     * linear bis 20 bei +3 SD), sonst als absolute Differenz zur Basis.
     */
    fun scoreRestingHr(z: Double?, diffValue: Double? = null): Int? {
        num(z)?.let { return if (it <= 0.5) 100 else max(20.0, 100 - (it - 0.5) * 32).roundToInt() }
        val diff = num(diffValue) ?: return null
        return when {
            diff <= 0 -> 100
            diff <= 3 -> (100 - diff * 10).roundToInt()
            diff <= 5 -> (70 - (diff - 3) * 10).roundToInt()
            // stetig an den Wert 50 bei +5 bpm anschließen
            else -> max(20.0, 50 - (diff - 5) * 5).roundToInt()
        }
    }

    /**
     * Subjektives Befinden: mit Historie gegen die eigene Streuung (100 bis +0,5 SD,
     * linear bis 15 bei +3 SD), ohne Historie absolut (100 bis Index ⅓, also bis „2 von 4"
     * im Mittel, linear bis 15 bei „alles schlecht").
     */
    fun scoreSubjective(z: Double?, index: Double?): Int? {
        num(z)?.let { return if (it <= 0.5) 100 else max(15.0, 100 - (it - 0.5) * 34).roundToInt() }
        val i = num(index) ?: return null
        return if (i <= 1.0 / 3) 100 else max(15.0, 100 - (i - 1.0 / 3) / (2.0 / 3) * 85).roundToInt()
    }

    fun buildScore(m: Metrics, p: ScoringParams = ScoringParams.DEFAULT): BaseScore {
        val w = p.weights
        val vp = p.validity
        /* Aktualität: eine Messung von gestern zählt mit halbem Gewicht, ältere werden
           angezeigt, aber nicht bewertet. Ein Tagesscore aus Werten von vorgestern wäre
           eine Aussage über vorgestern. */
        fun aged(c: ScoreComponent, age: Int?): ScoreComponent {
            val a = age ?: return c
            return when {
                a > vp.staleAfterDays -> c.copy(sub = null, ageDays = a, stale = true)
                a >= 1 -> c.copy(weight = c.weight * vp.yesterdayWeight, ageDays = a)
                else -> c.copy(ageDays = a)
            }
        }
        val sleepAge = listOfNotNull(m.sleepAgeDays, m.sleepScoreAgeDays).minOrNull()
        /* Dauer und Schlafscore können von verschiedenen Tagen stammen. Das Alter der
           Komponente ist das der jüngeren Quelle — die ältere darf dann aber nicht als
           heutiger Wert mitlaufen. Sind beide veraltet, bleiben sie für die Anzeige stehen;
           bewertet wird die Komponente dann ohnehin nicht. */
        val durFresh = (m.sleepAgeDays ?: 0) <= vp.staleAfterDays
        val scoreFresh = (m.sleepScoreAgeDays ?: 0) <= vp.staleAfterDays
        val useDur = durFresh || !scoreFresh
        val useScore = scoreFresh || !durFresh
        val comps = listOf(
            /* Eine Form-Zeile, die älter ist als die Altersgrenze (Lücke in der Wellness-Reihe),
               wird angezeigt, aber nicht bewertet — wie jeder andere veraltete Messwert. */
            ((m.formAgeDays ?: 0) > p.form.staleAfterDays).let { stale ->
                ScoreComponent(ComponentId.FORM, w.form, if (stale) null else scoreForm(m.tsbPct),
                    ageDays = m.formAgeDays.takeIf { stale }, stale = stale)
            },
            aged(ScoreComponent(ComponentId.HRV, w.hrv, if (m.confInvalid) null else scoreHrv(m.hrvZ)?.let { s ->
                var c = s
                /* Tageswert UND Trend: entschieden wird über das 7-Tage-Mittel, also muss es
                   auch in der Zahl stehen. Ein vorläufiges Band trägt noch keine Aussage; bei
                   niedriger HRV mit zugleich niedrigem Ruhepuls (mögliche Sättigung) zählt der
                   Trend nicht als Erholungsdefizit. */
                if (!m.hrvBandProvisional && !m.hrvLowRhrLow) scoreHrvTrend(m.hrvTrendZ, p)?.let { c = min(c, it) }
                if (m.hrvUnusual) c = min(c, p.hrv.unusualCap)          // Einzelwert zu hoch: möglicher Artefakt
                if (m.hrvSaturation) c = min(c, p.hrv.saturationCap)    // hoch UND verdächtiger Kontext
                c
            }), m.hrvAgeDays),
            aged(ScoreComponent(ComponentId.SLEEP, w.sleep,
                scoreSleep(m.sleepScore.takeIf { useScore }, m.sleepScoreZ, m.sleepHours.takeIf { useDur },
                    m.sleepAvgHours, m.sleepNeed, p)), sleepAge),
            aged(ScoreComponent(ComponentId.RHR, w.rhr, scoreRestingHr(m.rhrZ, m.restingHrDiff)), m.rhrAgeDays),
            aged(ScoreComponent(ComponentId.SUBJECTIVE, w.subjective, scoreSubjective(m.subjectiveZ, m.subjectiveIndex)),
                m.subjectiveAgeDays),
        )
        val available = comps.filter { it.sub != null }
        /* Ohne jeden physiologischen Messwert gibt es keinen Readiness-Score: die Form allein
           ist ein Modellwert aus dem eigenen Training, keine Messung des Zustands. */
        if (available.none { it.id != ComponentId.FORM }) return BaseScore(null, comps, true)
        val wSum = available.sumOf { it.weight }
        val withWeights = comps.map { c ->
            if (c.sub != null) c.copy(effectiveWeight = c.weight / wSum) else c
        }
        val total = withWeights.filter { it.sub != null }
            .sumOf { it.sub!! * it.effectiveWeight }.roundToInt()
        return BaseScore(total, withWeights, available.size < comps.size || comps.any { it.ageDays?.let { a -> a >= 1 } == true })
    }

    /**
     * Nicht-kompensatorische Sicherung („limitierender Faktor").
     *
     * Ein gewichteter Mittelwert erlaubt, dass eine starke Domäne eine kritisch schwache
     * überdeckt — physiologisch ist Erholung aber kein Mittelwert: der schwächste
     * Teilbereich begrenzt die Belastbarkeit.
     *
     * Autonome Marker dürfen einen Ruhetag allerdings nicht im Alleingang erzwingen. Ein
     * einzelner HRV-Einbruch ist ein Signal, aber tagesvariabel; erst wenn ein zweiter,
     * unabhängiger Marker mitzieht, ist die Evidenz konvergent.
     */
    /**
     * Bestätigt ein MESSWERT, dass die Belastung nicht verarbeitet ist? HRV (Trend oder
     * Tageseinbruch), erhöhter Ruhepuls, deutlich schlechter Schlaf oder erhöhtes subjektives
     * Befinden. Grundlage dafür, ob eine tiefe Form für sich allein Rot bedeuten darf.
     */
    fun measuredFatigue(comps: List<ScoreComponent>, m: Metrics, p: ScoringParams = ScoringParams.DEFAULT): Boolean {
        val sleepSub = comps.firstOrNull { it.id == ComponentId.SLEEP }?.sub
        return ((m.hrvSuppressed || m.hrvAcuteDrop || m.hrvWeekAlarm) && !m.confounded) || m.rhrElevated ||
            m.subjectiveElevated || (sleepSub != null && sleepSub <= p.sleep.corroborateSub)
    }

    fun limitingFactors(comps: List<ScoreComponent>, m: Metrics, p: ScoringParams = ScoringParams.DEFAULT): List<LimitingFactor> {
        val out = mutableListOf<LimitingFactor>()
        val lp = p.limits
        val sleepC = comps.firstOrNull { it.id == ComponentId.SLEEP }
        val rhrUp = m.rhrElevated
        val hrvLow = (m.hrvSuppressed || m.hrvAcuteDrop) && !m.confounded

        comps.forEach { c ->
            val sub = c.sub ?: return@forEach
            /* Autonome Marker und subjektive Angaben sind tagesvariabel: allein erzwingen sie
               keinen Ruhetag, erst mit einem unabhängigen zweiten Marker. */
            val autonomic = c.id == ComponentId.HRV || c.id == ComponentId.RHR || c.id == ComponentId.SUBJECTIVE
            val corroborated =
                (c.id == ComponentId.HRV && (rhrUp || m.subjectiveElevated)) ||
                (c.id == ComponentId.RHR && (hrvLow || m.subjectiveElevated)) ||
                (c.id == ComponentId.SUBJECTIVE && (hrvLow || rhrUp)) ||
                (sleepC?.sub != null && sleepC.sub <= p.sleep.corroborateSub) ||
                (m.tsbPct != null && m.tsbPct < p.form.corroborateBelowPct)
            /* Die FORM ist ein Modellwert aus der eigenen Trainingslast, keine Messung. Allein
               erzwingt auch sie keinen Ruhetag: erst wenn ein Messwert die Ermüdung bestätigt. */
            val formAlone = c.id == ComponentId.FORM && p.form.redNeedsCorroboration && !measuredFatigue(comps, m, p)
            val cap = (autonomic && (m.confounded || !corroborated)) || formAlone
            val evidence = when {
                c.id == ComponentId.FORM -> if (formAlone) Evidence.UNCONFIRMED else Evidence.CONFIRMED
                !autonomic -> Evidence.NOT_APPLICABLE
                m.confounded -> Evidence.EXTERNAL
                cap -> Evidence.UNCONFIRMED
                else -> Evidence.CONFIRMED
            }

            if (c.id == ComponentId.HRV) {
                // keine gültige Messung oder nur vorläufiges Band → kein Befund
                if (m.confInvalid || m.hrvBandProvisional) return@forEach
                /* HRV nach der Abweichung in SD-Einheiten einstufen, nicht nach der Punktzahl:
                   die Punkteskala ist eine Darstellungsentscheidung, die Abweichung von der
                   eigenen Basis dagegen das physiologische Maß. */
                val drop = -(m.hrvZ ?: return@forEach)
                if (drop >= lp.hrvStrongSd) out += LimitingFactor(LimitCode.HRV_STRONG,
                    if (cap) Severity.AMBER else Severity.RED, c.id, drop, evidence, cap)
                else if (drop >= lp.hrvBelowSd) out += LimitingFactor(LimitCode.HRV_BELOW,
                    Severity.AMBER, c.id, drop, evidence)
                return@forEach
            }

            if (sub <= lp.critical) out += LimitingFactor(LimitCode.COMPONENT_CRITICAL,
                if (cap) Severity.AMBER else Severity.RED, c.id, sub.toDouble(), evidence, cap)
            else if (sub <= lp.reduced) out += LimitingFactor(LimitCode.COMPONENT_REDUCED,
                Severity.AMBER, c.id, sub.toDouble(), evidence)
        }

        /* Schlaf: individuell statt normativ. Ein Defizit deckelt nur bei konvergenter
           Evidenz. */
        val deficit = m.sleepDeficit
        if (deficit != null && deficit >= p.sleep.deficitH) {
            val corr = mutableListOf<Corroborator>()
            if (hrvLow) corr += Corroborator.HRV_BELOW_SWC
            if (rhrUp) corr += Corroborator.RHR_ELEVATED
            if (corr.isNotEmpty()) out += LimitingFactor(LimitCode.SLEEP_DEFICIT,
                if (deficit >= p.sleep.deficitRedH && corr.size >= 2) Severity.RED else Severity.AMBER,
                ComponentId.SLEEP, deficit, corroborators = corr)
        }
        /* Subjektiv: Erschöpfung oder Muskelkater auf der schlechtesten Stufe deckelt die
           Intensität. Zum Ruhetag wird es erst, wenn ein objektiver Marker mitzieht —
           dieselbe Konvergenz-Regel wie bei den autonomen Markern. */
        if (m.subjectiveWorst) {
            val corr = mutableListOf<Corroborator>()
            if (m.hrvRecoveryAlarm && !m.confounded) corr += Corroborator.HRV_ALARM
            if (rhrUp) corr += Corroborator.RHR_ELEVATED
            out += LimitingFactor(LimitCode.SUBJECTIVE_WORST, if (corr.isEmpty()) Severity.AMBER else Severity.RED,
                ComponentId.SUBJECTIVE, corroborators = corr)
        }

        /* Absoluter Sicherheitsboden: unter sechs Stunden im Wochenschnitt sind Leistungs-
           und Immuneinbußen so konsistent belegt, dass Gewöhnung sie nicht aufhebt; unter
           fünf Stunden ist das ein Grund für einen Ruhetag. */
        val s7 = m.sleep7Effective
        if (s7 != null && s7 < p.sleep.floorH)
            out += LimitingFactor(LimitCode.SLEEP_FLOOR,
                if (s7 < p.sleep.floorRedH) Severity.RED else Severity.AMBER, ComponentId.SLEEP, s7)

        return out
    }

    /**
     * @param score angezeigter Tageswert (Basis abzüglich Belastung)
     * @param baseScore reiner Erholungszustand aus den Messwerten, OHNE Belastungsabzug
     *
     * Die Ampel richtet sich nach dem BASISWERT, nicht nach dem angezeigten Score.
     * Andernfalls wirkt die Belastung doppelt: einmal, indem sie den Score senkt, und
     * ein zweites Mal über die Belastungsregeln unten.
     *
     * Die Aufgabenteilung ist deshalb: die Messwerte sagen, wie erholt du BIST; die
     * Belastungsregeln sagen, was angesichts des zuletzt Trainierten SINNVOLL ist.
     */
    fun buildRecommendation(score: Int?, m: Metrics, lh: LoadHistory, limits: List<LimitingFactor>,
                            comps: List<ScoreComponent> = emptyList(), baseScore: Int? = null,
                            p: ScoringParams = ScoringParams.DEFAULT): Recommendation {
        if (score == null) return Recommendation(Verdict.UNKNOWN)
        val vp = p.verdict

        val band = baseScore ?: score
        var r = if (band >= vp.green) Verdict.GREEN else if (band >= vp.amber) Verdict.AMBER else Verdict.RED
        val notes = mutableListOf<Note>()
        fun note(c: NoteCode) { notes += Note(c) }

        /* TIEFE FORM. Rot nur, wenn ein Messwert die Ermüdung bestätigt; sonst Gelb. Die Form
           ist aus der Last gerechnet — in einem geplanten Belastungsblock mit unauffälliger
           HRV und unauffälligem Ruhepuls wäre ein tägliches Rot genau die Doppelzählung der
           Last, die der Leitsatz „die gemessene Erholung entscheidet" ausschließt. */
        val deepForm = m.tsbPct != null && m.tsbPct < p.form.redBelowPct && (m.formAgeDays ?: 0) <= p.form.staleAfterDays
        val deepFatigue = deepForm && (!p.form.redNeedsCorroboration || measuredFatigue(comps, m, p))
        if (deepFatigue) { r = Verdict.RED; note(NoteCode.FORM_DEEP_FATIGUE) }
        else if (deepForm) { if (r == Verdict.GREEN) r = Verdict.AMBER; note(NoteCode.FORM_DEEP_UNCONFIRMED) }
        if (lh.forceRest) { r = Verdict.RED; note(NoteCode.LOAD_FORCE_REST) }
        else if (lh.restDayDue && r == Verdict.GREEN) { r = Verdict.AMBER; note(NoteCode.REST_DAY_DUE) }
        else if (lh.capIntensity && r == Verdict.GREEN) {
            /* Die gemessene Erholung entscheidet, nicht der Abstand (Rønnestad: HIT an
               aufeinanderfolgenden Tagen; Vesterinen/Düking: HRV-gesteuerte Steuerung).
               Ein zweiter Qualitätstag ist zulässig, wenn die Marker unauffällig sind. Als
               Sicherung bleibt die Blockgrenze. */
            /* Ein als Störfaktor markierter Messtag darf den zweiten Qualitätstag nicht
               blockieren: bei einem Artefakt gibt es keine gültige Messung, bei externer
               Ursache greift ohnehin die eigene Regel weiter unten. */
            val hrvLow = (m.hrvSuppressed || m.hrvAcuteDrop || m.hrvWeekAlarm) && !m.confounded
            val recoveryClear = !hrvLow && !m.rhrElevated &&
                (comps.firstOrNull { it.id == ComponentId.SLEEP }?.sub ?: 100) >= vp.recoverySleepSub &&
                (m.tsbPct == null || m.tsbPct > p.form.corroborateBelowPct) &&
                limits.none { it.severity == Severity.RED }

            /* Für die MORGENLAGE zählt die Serie bis gestern: die Einheit von heute darf die
               Empfehlung, mit der man in den Tag gegangen ist, nicht nachträglich ändern. */
            if (lh.qualityStreakMorning >= vp.qualityStreakMax) { r = Verdict.AMBER; note(NoteCode.QUALITY_STREAK_END) }
            /* Großer Umfangstag und harter Intervalltag nach DERSELBEN Regel: die Marker
               entscheiden. Früher sperrte ein großer Vortag die Intensität auch bei perfekten
               Messwerten, ein harter Intervalltag dagegen nicht. */
            else if (!recoveryClear || (!lh.hardYesterday && !vp.bigDayMarkersDecide)) {
                r = Verdict.AMBER
                note(if (lh.hardYesterday) NoteCode.HARD_YESTERDAY_NOT_RECOVERED else NoteCode.BIG_DAY_YESTERDAY)
            }
            else note(if (lh.hardYesterday) NoteCode.SECOND_QUALITY_DAY else NoteCode.BIG_DAY_RECOVERED)
        }
        if (m.hrvSuppressed && !m.confounded && r == Verdict.GREEN) { r = Verdict.AMBER; note(NoteCode.HRV_BELOW_BAND) }
        /* Niedrige HRV bei zugleich niedrigem Ruhepuls: mögliche parasympathische Sättigung
           (Kiviniemi 2004, Plews 2013) — typisch im Taper und in Hochform. Hinweis, kein Deckel. */
        if (m.hrvLowRhrLow && !m.confounded) note(NoteCode.HRV_LOW_RHR_LOW)
        /* HRV deutlich unter und Ruhepuls deutlich über der Basis an ZWEI Morgen in Folge:
           möglicher Infekt. Als Eintagesregel unbrauchbar (einzelne schlechte Nächte), über
           zwei Tage selten und ernst zu nehmen. */
        if (m.infectionPattern && !m.confounded) {
            if (r == Verdict.GREEN) r = Verdict.AMBER
            note(NoteCode.INFECTION_PATTERN)
        }
        /* BESCHWERDEN. Eine Verletzung sieht keiner der Messwerte. Ab „deutlich“ kein grünes Licht
           für Intensität — ob überhaupt trainiert wird, entscheidet der Schmerz, nicht die App. */
        val inj = m.subjectiveInjury
        if (inj != null && inj >= p.subjective.injuryCapAt) {
            if (r == Verdict.GREEN) r = Verdict.AMBER
            note(NoteCode.INJURY_REPORTED)
        }

        /* Hohe HRV bei verdächtigem Kontext: möglicherweise funktionelle Überlastung. */
        if (m.hrvSaturation && !m.confounded) {
            if (r == Verdict.GREEN) r = Verdict.AMBER
            note(NoteCode.HRV_SATURATION)
        }

        /* Abfallender Wochentrend gegen die vier Wochen davor: ein PLANUNGSSIGNAL über Wochen,
           kein Tagesbefund. Die Tagesentscheidung trägt bereits das 7-Tage-Mittel gegen die
           lange Basis (hrvSuppressed) — beide als Deckel zu führen, hätte dieselbe Evidenz
           doppelt gezählt und die Fehlalarme addiert. */
        if (m.hrvWeekAlarm && !m.confounded) note(NoteCode.HRV_WEEK_ALARM)

        limits.forEach { l ->
            if (l.severity == Severity.RED) { r = Verdict.RED; notes += Note(NoteCode.LIMITING_FACTOR, l) }
            else if (r == Verdict.GREEN) { r = Verdict.AMBER; notes += Note(NoteCode.LIMITING_FACTOR, l) }
        }

        /* Mindestdatenlage: GRÜN verlangt einen gültigen, aktuellen AUTONOMEN Messwert.
           Form und Schlaf allein sagen nichts darüber, wie das Nervensystem die Belastung
           verarbeitet hat. „Gültig" heißt: gegen eine belastbare eigene Basis gelesen — die HRV
           mit festem Band, der Ruhepuls mit eigener Streuung (rhrZ). Der Ruhepuls als bloße
           Differenz zum Mittel aus drei Vortagen zählte sonst schon am fünften Tag als Befund. */
        val autonomic = comps.any {
            it.sub != null && ((it.id == ComponentId.HRV && !m.hrvBandProvisional) ||
                (it.id == ComponentId.RHR && m.rhrZ != null))
        }
        if (!autonomic && r == Verdict.GREEN) { r = Verdict.AMBER; note(NoteCode.INSUFFICIENT_PHYSIOLOGY) }

        if (m.tsbPct != null && m.tsbPct > p.form.veryHighAbovePct && r == Verdict.GREEN) note(NoteCode.FORM_VERY_HIGH)
        if (m.acwr != null && m.acwr > vp.acwrNote) note(NoteCode.ACWR_HIGH)
        /* Reiner Hinweis ohne Wirkung auf die Ampel: ein deutlich niedrigeres Morgengewicht ist
           fast immer Flüssigkeit und Glykogen — und erklärt mitunter einen erhöhten Ruhepuls. */
        if (m.weight?.acuteDrop == true) note(NoteCode.WEIGHT_ACUTE_DROP)

        when {
            m.confIllness -> { r = Verdict.RED; note(NoteCode.ILLNESS) }
            m.confInvalid && !m.confExternal -> note(NoteCode.HRV_ARTIFACT)
            m.confExternal -> {
                val trainingReason = lh.forceRest || deepFatigue ||
                    limits.any { it.severity == Severity.RED }
                if (r == Verdict.RED && !trainingReason) r = Verdict.AMBER
                if (r == Verdict.GREEN) r = Verdict.AMBER
                note(NoteCode.EXTERNAL_CAUSE)
            }
        }

        /* Hinweise, die Intensität gutheißen, entstehen VOR den späteren Deckeln (HRV-Trend, Infekt,
           Beschwerden, Störfaktor). Ist die Ampel danach nicht mehr grün, widersprächen sie dem
           Ergebnis — am Gerät gesehen: „zweiter Qualitätstag vertretbar" neben „heute keine Intensität". */
        if (r != Verdict.GREEN) notes.removeAll { it.code == NoteCode.SECOND_QUALITY_DAY || it.code == NoteCode.BIG_DAY_RECOVERED }

        /* Ist heute bereits trainiert worden, wechselt die Fragestellung: der Score
           beschreibt die Bereitschaft VOR der Einheit. */
        return Recommendation(if (lh.trainedToday) Verdict.DONE else r, r, notes)
    }
}
