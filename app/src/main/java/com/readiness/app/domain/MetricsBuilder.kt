package com.readiness.app.domain

import java.time.LocalDate
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Baut aus Wellness-Reihe und Einheiten die Tageskennwerte auf.
 *
 * Im Prototyp war das ein Teil der 237-Zeilen-Ladefunktion, die zugleich Netzabruf und
 * Rendering erledigte. Hier ist es eine reine Funktion ohne Seiteneffekte: gleiche
 * Eingaben, gleiches Ergebnis, ohne Emulator testbar.
 */
object MetricsBuilder {

    /**
     * Neuester Eintrag mit gültigem Wert, höchstens `lookback` KALENDERTAGE vor `today`.
     * Früher zählte der Rückblick Zeilen — bei lückenhafter Reihe reichte er damit beliebig
     * weit zurück, und ein Wert von vorgestern ging ohne Kennzeichnung als „heute" durch.
     */
    private fun latestIndex(w: List<WellnessDay>, today: LocalDate, lookback: Int, sel: (WellnessDay) -> Double?): Int {
        for (i in w.indices.reversed()) {
            val back = Stats.daysBefore(w[i].date, today) ?: continue
            if (back < 0) continue
            if (back > lookback) return -1
            if (Stats.valid(sel(w[i])) != null) return i
        }
        return -1
    }

    /** Gültige Werte der `days` Kalendertage VOR `date`, gestörte Tage ausgenommen. */
    private fun history(w: List<WellnessDay>, date: String, days: Int, exclude: Set<String>,
                        sel: (WellnessDay) -> Double?): List<Double> {
        val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return emptyList()
        return w.mapNotNull { row ->
            if (row.date in exclude) return@mapNotNull null
            val back = Stats.daysBefore(row.date, d) ?: return@mapNotNull null
            if (back in 1..days) Stats.valid(sel(row)) else null
        }
    }

    /** Standardwert-Abweichung gegen die eigene Historie (Ausreißer entfernt, SD mit Boden). */
    private data class Norm(val mean: Double, val sd: Double?, val n: Int)

    private fun norm(values: List<Double>, sdFloor: Double, minForSd: Int): Norm? {
        val v = Stats.withoutOutliers(values, 3.0, sdFloor)
        if (v.size < 3) return null
        val sd = if (v.size >= minForSd) max(Stats.sampleSd(v) ?: 0.0, sdFloor) else null
        return Norm(v.average(), sd, v.size)
    }

    fun build(wellness: List<WellnessDay>, sessions: List<Session>, cfg: AnalysisConfig, today: LocalDate): Metrics {
        if (wellness.isEmpty()) return Metrics()
        val p = cfg.params
        val w = wellness.sortedBy { it.date }
        val confounded = cfg.confoundedDays
        val last = w.last()

        /* FORM VOR DEM TAG. intervals.icu schreibt CTL/ATL eines Tages einschließlich seiner
           Einheiten. Die heutige Zeile verändert sich also, sobald trainiert wurde — ein
           Morgen-Score daraus sänke durch genau das Training, dessen Bereitschaft er
           beschreiben soll. Maßgeblich ist deshalb der Stand am Ende des Vortags. */
        val todayIso = today.toString()
        val formRow = w.lastOrNull { it.date < todayIso && Stats.finite(it.ctl) && Stats.finite(it.atl) }
        val formSrc = formRow ?: last.takeIf { Stats.finite(it.ctl) && Stats.finite(it.atl) }
        val formCtl = formSrc?.ctl; val formAtl = formSrc?.atl
        val tsb = if (formCtl != null && formAtl != null) formCtl - formAtl else null
        var m = Metrics(
            dataDate = last.date, ctl = last.ctl, atl = last.atl,
            tsb = tsb, formCtl = formCtl, formAtl = formAtl,
            tsbPct = if (tsb != null && formCtl != null) tsb / max(formCtl, p.form.minCtl) * 100 else null,
            formFromToday = formRow == null && formSrc != null,
            formAgeDays = formSrc?.let { Stats.daysBefore(it.date, today) },
            ramp7 = formRow?.let { fr ->
                /* CTL-Zuwachs der letzten sieben abgeschlossenen Tage — dieselbe Größe wie
                   `rampRate` in intervals.icu (am echten Abruf exakt nachgerechnet). */
                val d0 = runCatching { LocalDate.parse(fr.date) }.getOrNull() ?: return@let null
                val before = d0.minusDays(7).toString()
                val prevCtl = w.firstOrNull { it.date == before }?.ctl?.takeIf { Stats.finite(it) }
                if (prevCtl != null && fr.ctl != null) fr.ctl - prevCtl else null
            },
            /* Ein Nickerchen gehört zum HEUTIGEN Tag — nicht zur letzten Wellness-Zeile und nicht
               zum HRV-Messtag. Solange die heutige Messung fehlte, landete ein Nap von heute
               sonst auf dem Vortag und zählte zur falschen Nacht. */
            napMinutes = cfg.napMinutesByDay[todayIso] ?: 0, napDate = todayIso,
        )

        // ---- HRV: Trend des 7-Tage-Mittels gegen ein langes, robustes Normalband ----
        val vp = p.validity
        val hrvIdx = latestIndex(w, today, vp.lookbackDays) { it.hrv }
        val hrvDate = if (hrvIdx >= 0) runCatching { LocalDate.parse(w[hrvIdx].date) }.getOrNull() else null
        if (hrvIdx >= 0 && hrvDate != null) {
            val hp = p.hrv
            val v = w[hrvIdx].hrv!!
            val lnToday = ln(v)
            m = m.copy(hrvAgeDays = Stats.daysBefore(w[hrvIdx].date, today))
            /* Ln-Werte nach Abstand zum Messtag (0 = Messtag). Störfaktor-Tage fallen aus
               Basis, Streuung und Trend heraus — sie beschreiben nicht den Trainingszustand. */
            val lnByBack = HashMap<Int, Double>()
            for (k in 0..hrvIdx) {
                if (w[k].date in confounded) continue
                val back = Stats.daysBefore(w[k].date, hrvDate) ?: continue
                if (back in 0..(hp.refDays + hp.rollDays + hp.refGapDays)) Stats.valid(w[k].hrv)?.let { lnByBack[back] = ln(it) }
            }
            fun window(endBack: Int, days: Int) = (endBack until endBack + days).mapNotNull { lnByBack[it] }

            /* Vergleichswert für die Prozentanzeige: geometrisches Mittel der sieben Vortage —
               dieselbe Skala wie das Band, sonst widersprechen sich Anzeige und Einstufung. */
            val prev7 = window(1, hp.rollDays)
            m = m.copy(hrv = v, hrvDate = w[hrvIdx].date,
                hrvDeviationPct = if (prev7.size >= 3) (exp(lnToday - prev7.average()) - 1) * 100 else null)

            /* Referenz: die Vortage im Referenzfenster, ohne Ausreißer. Die Streuung aus nur
               sieben Werten (bisher) hat selbst rund 30 % Unsicherheit — das Band sprang
               täglich, und mit ihm jede Schwelle, die in SWC-Einheiten gemessen wurde. */
            val refRaw = window(1 + hp.refGapDays, hp.refDays)
            val bounds = if (hp.trendOutlierFilter) Stats.outlierBounds(refRaw, hp.outlierK, hp.sdFloor) else null
            val ref = Stats.withoutOutliers(refRaw, hp.outlierK, hp.sdFloor)
            if (ref.size >= hp.bandMinValues) {
                val base = ref.average()
                val sd = max(Stats.sampleSd(ref) ?: 0.0, hp.sdFloor)
                val swc = hp.swcFactor * sd
                val provisional = ref.size < hp.bandFullValues
                val z = (lnToday - base) / sd
                val roll = window(0, hp.rollDays).takeIf { it.size >= hp.rollMin }
                /* GLEICHES MASS FÜR BEIDE SEITEN. Die Referenz verwirft Ausreißernächte; blieben
                   sie im 7-Tage-Mittel, zöge eine einzelne Nacht von −5 SD das Mittel allein um
                   0,7 SD nach unten und hielte die Ampel eine Woche auf Gelb — gegen eine Basis,
                   die genau solche Nächte nicht kennt. An echten Daten mit rund 12 %
                   Ausreißernächten meldete die Regel so an 27 % der Tage „unterdrückt", 88 %
                   davon allein wegen ein bis zwei Einzelnächten. Die Ausreißernacht selbst
                   bleibt über den Tageswert wirksam (z, Limits). Bleiben nach dem Bereinigen zu
                   wenige Werte, ist die Woche selbst der Befund: dann entscheidet der Median
                   der unbereinigten Werte. */
                fun cleaned(vals: List<Double>, minN: Int): List<Double>? {
                    val b = bounds ?: return vals
                    return vals.filter { it >= b.first && it <= b.second }.takeIf { it.size >= minN }
                }
                fun robustMean(vals: List<Double>, minN: Int): Double? =
                    if (vals.size < minN) null else cleaned(vals, minN)?.average() ?: Stats.median(vals)
                val rollMean = robustMean(window(0, hp.rollDays), hp.rollMin)

                /* Variabilität der Variabilität: CV der letzten 7 Tage gegen den üblichen CV,
                   ermittelt als Median der rollierenden CVs im Referenzfenster. Ein deutlich
                   ERHÖHTER CV gilt als Zeichen gestörter Homöostase (Flatt & Esco 2016). Plews
                   2012 beschreibt den anderen Fall — FALLENDER CV bei zugleich fallendem
                   Mittel auf dem Weg in die Überlastung; den deckt hier der Trend ab. */
                fun cv(vals: List<Double>): Double? =
                    if (vals.size >= hp.rollMin) Stats.sampleSd(vals)?.let { it / vals.average() * 100 } else null
                /* Auch der CV aus den bereinigten Fenstern: eine Ausreißernacht verdoppelt den CV
                   ihrer Woche — zusammen mit dem jetzt bereinigten Mittel meldete die
                   Überaktivitätsregel sonst „hohe HRV bei unruhigem Verlauf", wo nur eine
                   schlechte Nacht in einer guten Woche lag. */
                fun cvOf(vals: List<Double>): Double? = cv(cleaned(vals, hp.rollMin) ?: vals)
                val cv7 = roll?.let { cvOf(it) }
                val cvRef = Stats.median((1..hp.refDays).mapNotNull { cvOf(window(it, hp.rollDays)) })

                m = m.copy(
                    hrvLn = lnToday, hrvLnBase = base, hrvLnSd = sd,
                    hrvBandLo = exp(base - swc), hrvBandHi = exp(base + swc),
                    hrvBandProvisional = provisional, hrvBandValues = ref.size,
                    hrvZ = z, hrvRoll7 = rollMean, hrvTrendZ = rollMean?.let { (it - base) / sd },
                    hrvSuppressed = !provisional && rollMean != null && rollMean < base - hp.trendSd * sd,
                    hrvAcuteDrop = !provisional && z <= -hp.acuteSd,
                    hrvAbove = lnToday > base + swc,
                    hrvUnusual = z > hp.unusualSd,
                    hrvCv7 = cv7, hrvCvRef = cvRef,
                )

                /* WOCHENTREND gegen die vier Wochen davor — Planungssignal über Wochen.
                   Die Wochenmittel werden NICHT-ÜBERLAPPEND gebildet: benachbarte
                   rollierende Fenster teilen sechs von sieben Tagen und sind hoch
                   korreliert, ihre Streuung unterschätzt die Unsicherheit erheblich. */
                fun weekMean(from: Int): Pair<Double, Int>? =
                    window(from, 7).let { w7 -> robustMean(w7, 3)?.let { it to w7.size } }
                val cur = weekMean(0)
                val refs = listOf(weekMean(7), weekMean(14), weekMean(21), weekMean(28)).filterNotNull()
                if (!provisional && cur != null && refs.size >= hp.weekMinRefWeeks) {
                    val refM = refs.map { it.first }.average()
                    var wSd = Stats.sampleSd(refs.map { it.first }) ?: 0.0
                    /* Untergrenze: Standardfehler der DIFFERENZ aus aktueller Woche und
                       Referenzmittel — nicht nur der aktuellen Woche. Die Streuung aus drei
                       bis vier Wochenmitteln ist selbst zu unsicher, um allein zu tragen. */
                    val nRef = refs.sumOf { it.second }
                    wSd = max(wSd, sd * sqrt(1.0 / cur.second + 1.0 / nRef))
                    /* Zwei Schwellen: die Literatur-SWC von 0,5 SD ist als „kleinste
                       bedeutsame Änderung" definiert, nicht als Signifikanztest — bei
                       stabilem Verlauf fällt ein Wochenmittel rein zufällig in rund 32 %
                       der Fälle darunter. Als Anzeige richtig, als Auslöser einer
                       Intensitätsbegrenzung viel zu locker. Gehandelt wird ab 1,5 SD. */
                    val swcWeek = p.hrv.swcFactor * wSd
                    val actWeek = p.hrv.weekActSd * wSd
                    m = m.copy(
                        hrvWeek = exp(cur.first), hrvWeekRef = exp(refM),
                        hrvWeekDevPct = (exp(cur.first) / exp(refM) - 1) * 100,
                        hrvWeekDown = (cur.first - refM) < -swcWeek,
                        hrvWeekAlarm = (cur.first - refM) < -actWeek,
                        hrvWeekUp = (cur.first - refM) > swcWeek,
                    )
                }
            }
        }

        /* Veraltete HRV (älter als gestern) wird angezeigt, trägt aber keine Entscheidung. */
        if ((m.hrvAgeDays ?: 0) > vp.staleAfterDays) m = m.copy(
            hrvSuppressed = false, hrvAcuteDrop = false, hrvWeekAlarm = false, hrvWeekDown = false)

        /* STÖRFAKTOREN gelten für den Bezugstag des Tageseintrags: den HRV-Messtag, solange
           die Messung aktuell ist — sonst heute. Früher hing der Eintrag allein an der
           HRV-Messung: ohne HRV-Wert ließ sich weder eine Krankheit noch ein Nap eintragen,
           und eine eingetragene Krankheit blieb ohne Wirkung. */
        val hrvDay = m.hrvDate?.takeIf { (m.hrvAgeDays ?: Int.MAX_VALUE) <= vp.staleAfterDays }
        val entryDate = hrvDay ?: todayIso
        val causes = cfg.confounders[entryDate].orEmpty()
        val kinds = causes.mapNotNull { Confounders.byKey(it)?.kind }
        /* Krankheit zählt auch, wenn sie für HEUTE eingetragen ist und die HRV noch von gestern
           stammt — sie endet nicht dadurch, dass die Uhr noch nicht synchronisiert hat. */
        val illness = ConfounderKind.MEDICAL in kinds ||
            cfg.confounders[todayIso].orEmpty().any { Confounders.byKey(it)?.kind == ConfounderKind.MEDICAL }
        m = m.copy(entryDate = entryDate)
        if (causes.isNotEmpty() || illness) m = m.copy(
            confounded = causes.isNotEmpty(),
            confounderKeys = causes,
            confIllness = illness,
            confInvalid = ConfounderKind.INVALID in kinds,
            confExternal = ConfounderKind.EXTERNAL in kinds && !illness,
        )

        /* ---- Ruhepuls: gegen die EIGENE Streuung, nicht in absoluten Schlägen ----
           +3 bpm sind bei einer Tagesstreuung von 1,5 bpm ein klares Signal, bei 4 bpm
           Rauschen. Basis und Streuung über das Referenzfenster, Ausreißer entfernt. */
        val rp = p.rhr
        val rhrIdx = latestIndex(w, today, vp.lookbackDays) { it.restingHr }
        if (rhrIdx >= 0) {
            val v = w[rhrIdx].restingHr!!
            val n = norm(history(w, w[rhrIdx].date, rp.refDays, confounded) { it.restingHr }, rp.sdFloor, rp.minValues)
            /* 7-Tage-Mittel des Ruhepulses in SD der Tagesstreuung — Gegenstück zum HRV-Trend.
               Ein einzelner niedriger Morgen ist Rauschen (an jedem dritten Tag ≤ −0,5 SD),
               ein niedriges Wochenmittel nicht. */
            val rhrDay = runCatching { LocalDate.parse(w[rhrIdx].date) }.getOrNull()
            val week = (0..rhrIdx).mapNotNull { k ->
                val back = rhrDay?.let { Stats.daysBefore(w[k].date, it) } ?: return@mapNotNull null
                if (back !in 0 until p.hrv.rollDays || w[k].date in confounded) null
                else w[k].restingHr?.takeIf { Stats.finite(it) && it > 0 }
            }
            m = m.copy(restingHr = v, restingHrBase = n?.mean, restingHrDiff = n?.let { v - it.mean },
                restingHrSd = n?.sd, rhrZ = n?.sd?.let { (v - n.mean) / it },
                rhrWeekZ = n?.sd?.takeIf { week.size >= p.hrv.rollMin }?.let { (week.average() - n.mean) / it },
                rhrAgeDays = Stats.daysBefore(w[rhrIdx].date, today))
        }
        val rhrFresh = (m.rhrAgeDays ?: 0) <= vp.staleAfterDays
        val rhrUp = rhrFresh && (m.rhrZ?.let { it >= rp.corroborateZ }
            ?: (m.restingHrDiff != null && m.restingHrDiff >= rp.corroborateBpm))
        m = m.copy(rhrElevated = rhrUp)

        /* ---- Subjektives Befinden (Hooper & Mackinnon 1995; Saw 2016) ----
           Mittel der angegebenen Items, auf 0 (bestens) … 1 (schlecht) normiert und gegen
           die eigene Historie gelesen: wer immer „mittel" angibt, hat an einem „mittel"-Tag
           keinen Befund. Die Skala (1–4, manche Quellen 1–5) wird aus den Daten abgeleitet. */
        val sjp = p.subjective
        val scaleMax = if (w.any { r -> r.subjective?.items?.any { it > 4.0 } == true }) 5.0 else 4.0
        fun subjIndex(e: SubjectiveEntry?): Double? =
            e?.wellbeing?.takeIf { it.isNotEmpty() }?.map { ((it - 1) / (scaleMax - 1)).coerceIn(0.0, 1.0) }?.average()
        val sjIdx = latestIndex(w, today, vp.lookbackDays) { subjIndex(it.subjective)?.plus(1.0) }   // +1: 0 ist gültig
        if (sjIdx >= 0) {
            val e = w[sjIdx].subjective!!
            val idx = subjIndex(e)!!
            val n = norm(history(w, w[sjIdx].date, sjp.refDays, confounded) { subjIndex(it.subjective)?.plus(1.0) }
                .map { it - 1.0 }, sjp.sdFloor, sjp.minValues)
            val z = n?.sd?.let { (idx - n.mean) / it }
            val fresh = (Stats.daysBefore(w[sjIdx].date, today) ?: 99) <= vp.staleAfterDays
            m = m.copy(subjective = e, subjectiveIndex = idx, subjectiveBase = n?.mean, subjectiveZ = z,
                subjectiveAgeDays = Stats.daysBefore(w[sjIdx].date, today), subjectiveScaleMax = scaleMax,
                subjectiveElevated = fresh && (z?.let { it >= sjp.elevatedZ } ?: (idx >= sjp.elevatedAbsolute)),
                subjectiveWorst = fresh && listOfNotNull(e.fatigue, e.soreness).any { it >= scaleMax })
        }
        /* Beschwerden zählen nur, wenn sie von heute oder gestern stammen. */
        val injIdx = latestIndex(w, today, vp.lookbackDays) { it.subjective?.injury?.takeIf { v -> v.isFinite() && v >= 1 } }
        if (injIdx >= 0 && (Stats.daysBefore(w[injIdx].date, today) ?: 99) <= vp.staleAfterDays)
            m = m.copy(subjectiveInjury = w[injIdx].subjective?.injury)

        // ---- Verknüpfte autonome Signale (brauchen HRV und Ruhepuls) ----
        /* Ein akuter HRV-Einbruch allein ist tagesvariabel. Zum Alarm wird er erst, wenn der
           Trend oder der Ruhepuls mitzieht — konvergente, unabhängige Evidenz. */
        /* PARASYMPATHISCHE SÄTTIGUNG (Kiviniemi 2004, Plews 2013): niedrige HRV bei zugleich
           NIEDRIGEM Ruhepuls — typisch im Taper und in Hochform, wenn der Vagotonus so hoch
           ist, dass die Variabilität wieder sinkt. Das ist kein Erholungsdefizit: der Trend
           gilt dann nicht als „unterdrückt", es bleibt ein Hinweis. Bei erhöhtem oder
           normalem Ruhepuls ändert sich nichts. */
        if (m.hrvSuppressed && rhrFresh && !m.hrvAcuteDrop && !rhrUp &&
            (m.rhrWeekZ?.let { it <= -p.hrv.lowRhrLowZ } == true))
            m = m.copy(hrvSuppressed = false, hrvLowRhrLow = true)

        /* INFEKTMUSTER: HRV deutlich unter UND Ruhepuls deutlich über der Basis, heute und
           gestern. Eine einzelne solche Nacht ist häufig und harmlos (an echten Daten 11 %
           der Morgen, gehäuft am Wochenende); zwei in Folge sind selten (7 Fälle in 22
           Monaten). Gestern wird gegen dieselbe Basis und Streuung gelesen wie heute. */
        run {
            val ip = p.hrv
            val base = m.hrvLnBase; val sd = m.hrvLnSd; val rBase = m.restingHrBase; val rSd = m.restingHrSd
            if (base == null || sd == null || rBase == null || rSd == null || m.hrvBandProvisional) return@run
            if ((m.hrvAgeDays ?: 9) != 0 || (m.rhrAgeDays ?: 9) != 0) return@run
            val y = w.firstOrNull { it.date == today.minusDays(1).toString() } ?: return@run
            if (y.date in confounded) return@run
            val yHrv = Stats.valid(y.hrv) ?: return@run
            val yRhr = y.restingHr?.takeIf { Stats.finite(it) && it > 0 } ?: return@run
            val todayHit = (m.hrvZ ?: 0.0) <= -ip.infectionHrvSd && (m.rhrZ ?: 0.0) >= ip.infectionRhrZ
            val yHit = (ln(yHrv) - base) / sd <= -ip.infectionHrvSd && (yRhr - rBase) / rSd >= ip.infectionRhrZ
            if (todayHit && yHit) m = m.copy(infectionPattern = true)
        }

        m = m.copy(hrvRecoveryAlarm = m.hrvAcuteDrop && (m.hrvSuppressed || rhrUp))
        /* PARASYMPATHISCHE ÜBERAKTIVITÄT. Ein hohes 7-Tage-Mittel ist zunächst gute vagale
           Erholung. Bei funktionell überlasteten Athleten steigt die HRV aber ebenfalls
           (Le Meur 2013), hier zusätzlich gelesen mit instabilen Tageswerten (Flatt & Esco
           2016) oder hoher Last. Erst diese Kombination macht den hohen Wert verdächtig —
           allein bleibt er eine gute Nachricht.
           (Nicht zu verwechseln mit „parasympathischer Sättigung": das ist NIEDRIGE HRV bei
           sehr niedrigem Ruhepuls, Kiviniemi 2004 / Plews 2013. Die Felder heißen aus
           historischen Gründen weiter `hrvSaturation`.) */
        val lnBase = m.hrvLnBase; val lnSd = m.hrvLnSd; val roll = m.hrvRoll7
        if (lnBase != null && lnSd != null && roll != null && !m.hrvBandProvisional &&
            (m.hrvAgeDays ?: 0) <= vp.staleAfterDays && roll > lnBase + p.hrv.saturationSd * lnSd &&
            /* Nicht an einem Morgen, dessen eigener Wert eingebrochen ist: das bereinigte Mittel
               bleibt dann hoch, der Tag selbst ist aber das Gegenteil von Überaktivität. */
            !m.hrvAcuteDrop) {
            val cvUp = m.hrvCv7 != null && m.hrvCvRef != null && m.hrvCv7 > p.hrv.cvRatio * m.hrvCvRef
            val loadHigh = m.tsbPct != null && m.tsbPct < p.form.corroborateBelowPct
            m = m.copy(hrvSaturation = cvUp || loadHigh || rhrUp || m.subjectiveElevated)
        }

        // ---- Schlaf ----
        val sp = p.sleep
        /* Garmin-Schlafscore gegen die eigene Verteilung: ein Wert von 71 ist für jemanden,
           der sonst bei 85 liegt, eine schlechte Nacht — für jemanden bei 68 eine gute. */
        val scIdx = latestIndex(w, today, vp.lookbackDays) { it.sleepScore }
        if (scIdx >= 0) {
            val v = w[scIdx].sleepScore!!
            val n = norm(history(w, w[scIdx].date, sp.needHistoryDays, emptySet()) { it.sleepScore }, sp.scoreSdFloor, sp.scoreMinValues)
            m = m.copy(sleepScore = v, sleepScoreBase = n?.mean, sleepScoreZ = n?.sd?.let { (v - n.mean) / it },
                sleepScoreAgeDays = Stats.daysBefore(w[scIdx].date, today))
        }
        /* Schlaf je Tag = Nacht + Nap DESSELBEN Datums, überall gleich gerechnet — Bedarf,
           Wochenschnitt und letzte Nacht. Nächte mit 0 Sekunden sind „nicht gemessen" (Uhr
           nicht getragen), keine durchwachte Nacht; sie zählten früher als 0 h mit und
           erzeugten Scheindefizite. */
        val nightByDate = LinkedHashMap<String, Double>()
        w.forEach { d -> Stats.valid(d.sleepSeconds)?.let { nightByDate[d.date] = it / 3600 + cfg.napHoursOn(d.date) } }
        val sIdx = latestIndex(w, today, vp.lookbackDays) { it.sleepSeconds }
        if (sIdx >= 0) {
            val date = w[sIdx].date
            val d0 = LocalDate.parse(date)   // gültig, sonst hätte latestIndex die Zeile übersprungen
            val prev = nightByDate.filterKeys { (Stats.daysBefore(it, d0) ?: -1) in 1..7 }.values.toList()
            m = m.copy(sleepHours = nightByDate[date], sleepNapHours = cfg.napHoursOn(date),
                sleepAvgHours = prev.takeIf { it.size >= 3 }?.average(),
                sleepAgeDays = Stats.daysBefore(date, today))
        }
        val s7 = mutableListOf<Double>(); val s30 = mutableListOf<Double>(); val sAll = mutableListOf<Double>()
        nightByDate.forEach { (date, total) ->
            val back = Stats.daysBefore(date, today) ?: return@forEach
            if (back in 0..6) s7 += total
            if (back in 0..29) s30 += total
            if (back in 0 until sp.needHistoryDays) sAll += total
        }
        /* Bedarf: selbst gesetzt, sonst aus der eigenen Historie — aber nie unter dem
           normativen Boden. Der eigene Median allein wäre zirkulär: chronischer Schlafmangel
           definierte sich selbst als Bedarf und bliebe für immer unsichtbar (Konsens für
           Erwachsene 7–9 h, für Athleten eher darüber; Walsh 2021). */
        val hist = if (sAll.size >= sp.needMinNights) Stats.median(sAll) else null
        val need = cfg.sleepNeedHours ?: hist?.let { max(it, sp.needFloorH) }
        val eff = if (s7.size >= sp.week7MinNights) s7.average() else null
        m = m.copy(
            sleep7Effective = eff,
            sleep30 = if (s30.size >= 14) s30.average() else null,
            sleepNeed = need, sleepNeedManual = cfg.sleepNeedHours != null,
            sleepNeedFloored = cfg.sleepNeedHours == null && hist != null && hist < sp.needFloorH,
            sleepDeficit = if (need != null && eff != null) need - eff else null,
        )

        /* ---- ACWR (nur Orientierung, kein Risiko-Gate) ----
           Exponentiell gewichtete Mittel über 7 und 28 Tage nach Williams (2017), beide bis
           einschließlich gestern — die veröffentlichte Definition, zu der auch die
           Hinweisschwelle 1,5 gehört. Die frühere Eigenkonstruktion (chronischer Teil endet
           acht Tage zurück) schlug mit derselben Schwelle deutlich früher an: an echten Daten
           39 statt 5 Tage über 1,5. Das Konzept als Verletzungsprädiktor gilt ohnehin als
           nicht belastbar (Impellizzeri 2020), und die Zahl trägt weitgehend dieselbe
           Information wie die Form. Der heutige, meist unvollständige Tag zählt nicht.
           Beide Mittel starten mit der ersten vorhandenen Tageslast: aus null heraus liefe
           das schnelle Mittel dem langsamen voraus, und eine kurze Historie sähe wie eine
           Laststeigerung aus. */
        val byDate = DayLoads.byDate(w, sessions, today)
        val la = 2.0 / (p.load.acwrAcuteDays + 1); val lc = 2.0 / (p.load.acwrChronicDays + 1)
        var acute = 0.0; var chronic = 0.0; var seen = false
        for (back in 120 downTo 1) {
            val l = byDate[today.minusDays(back.toLong()).toString()] ?: 0.0
            if (!seen) {
                if (l <= 0) continue
                seen = true; acute = l; chronic = l
                continue
            }
            acute = la * l + (1 - la) * acute
            chronic = lc * l + (1 - lc) * chronic
        }
        m = m.copy(acwr = when {
            seen && chronic > 0 -> acute / chronic
            (m.ctl ?: 0.0) > 0 && m.atl != null -> m.atl!! / m.ctl!!
            else -> null
        })

        // ---- Körpergewicht: Kontext, kein Teil des Scores ----
        m = m.copy(weight = BodyWeight.analyze(w, today, p.weight))

        return m
    }
}
