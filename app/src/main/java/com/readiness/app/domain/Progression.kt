package com.readiness.app.domain

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * FORMAUFBAU: Dosis gegen Antwort.
 *
 * Wissenschaftlicher Kern: CTL ist die DOSIS (Modell-Output aus dem eigenen
 * Trainings-Input), nicht die WIRKUNG. Steigende CTL heißt nicht „fitter". Um
 * Formaufbau zu belegen, braucht es Output-Marker — deshalb werden Dosis und Antwort
 * getrennt erhoben und über gleich lange Fenster verglichen.
 *
 * Deload-Robustheit ist eingebaut, nicht nachgereicht: lange Fenster, Maximum- bzw.
 * Median-Statistik und explizite Erkennung von Entlastungswochen. Im Taper sinkt die
 * Last, während die Leistung steigt — ein lastbasiertes Fortschrittsmaß wäre dort
 * aktiv irreführend.
 */
object ProgressionAnalyzer {

    private fun pct(now: Double?, prev: Double?): Double? =
        if (now != null && prev != null && prev != 0.0) (now / prev - 1) * 100 else null

    /** Eine aerobe Einheit: Intensität (IF), NP/HF, auf der Rolle?, mittlere Trittfrequenz. */
    private data class EfPoint(val x: Double, val y: Double, val trainer: Boolean, val cad: Double? = null)

    private data class EfResult(
        val now: Double?, val prev: Double?, val deltaPct: Double?, val band: Double,
        val adjusted: Boolean, val environment: EfEnvironment?, val nNow: Int, val nPrev: Int,
        val cadenceAdjusted: Boolean = false, val cadNow: Double? = null, val cadPrev: Double? = null,
    )

    /** Rauschband einer Differenz zweier Fenstermittel/-mediane: z · TE · √(1/n₁ + 1/n₂). */
    private fun diffBand(sd: Double?, n1: Int, n2: Int, minBand: Double, z: Double): Double =
        if (sd == null || n1 < 1 || n2 < 1) minBand else maxOf(minBand, z * sd * kotlin.math.sqrt(1.0 / n1 + 1.0 / n2))

    /**
     * Kleinste Quadrate für wenige Prädiktoren: zentriert, Normalgleichungen, Elimination in
     * der gegebenen Reihenfolge. Liefert null, wenn sich ein Prädiktor fast vollständig aus
     * den vorangehenden ergibt (weniger als `minIndependent` seiner Streuung ist eigenständig)
     * — sein Koeffizient wäre dann Rauschen.
     */
    private fun leastSquares(cols: List<DoubleArray>, y: DoubleArray, minIndependent: Double = 0.02): DoubleArray? {
        val k = cols.size; val n = y.size
        if (k == 0 || n < k + 2) return null
        val my = y.average()
        val c = cols.map { col -> val m = col.average(); DoubleArray(n) { col[it] - m } }
        val a = Array(k) { i ->
            DoubleArray(k + 1) { j ->
                var s = 0.0
                for (r in 0 until n) s += c[i][r] * (if (j < k) c[j][r] else y[r] - my)
                s
            }
        }
        val own = DoubleArray(k) { a[it][it] }
        for (i in 0 until k) {
            if (own[i] < 1e-9 || a[i][i] < minIndependent * own[i]) return null
            for (r in i + 1 until k) {
                val f = a[r][i] / a[i][i]
                for (j in i..k) a[r][j] -= f * a[i][j]
            }
        }
        val beta = DoubleArray(k)
        for (i in k - 1 downTo 0) {
            var s = a[i][k]
            for (j in i + 1 until k) s -= a[i][j] * beta[j]
            beta[i] = s / a[i][i]
        }
        return beta
    }

    /**
     * Aerobe Effizienz NP/HF, um Intensität UND Umgebung bereinigt.
     *
     * Beide Fenster gemeinsam auf NP/HF = a + b·Intensität (+ c·Rolle) + d·Fenster legen und
     * je Fenster den Median der um b und c zurückgerechneten Werte bilden. Gemeinsame
     * Schätzung, weil Steigung und Rollen-Versatz Eigenschaften des Athleten sind, nicht des
     * Zeitraums. Auf der Rolle liegt die HF bei gleicher Leistung meist höher (Wärme,
     * fehlender Fahrtwind) — ohne Bereinigung sähe ein Winter auf der Rolle wie Formverlust aus.
     *
     * Der FENSTERTERM d gehört in die Schätzung, auch wenn er selbst nicht herausgerechnet
     * wird: ohne ihn schluckt die Steigung jede echte Veränderung, die mit einer anderen
     * Intensitätsmischung zusammenfällt. Wer im aktuellen Zeitraum härter UND effizienter
     * fährt, bekam den Fortschritt als „Intensitätseffekt" wegbereinigt. Lassen sich Fenster
     * und Intensität nicht trennen (kaum Streuung innerhalb der Fenster), bleibt es beim
     * gemeinsamen Modell — das irrt dann in die vorsichtige Richtung.
     *
     * TRITTFREQUENZ als dritte Störgröße (+ e·rpm). Bei gleicher Leistung kostet eine höhere
     * Frequenz mehr Sauerstoff — die Beine selbst zu bewegen ist Arbeit —, die HF liegt höher
     * und NP/HF fällt, bei niedriger Leistung am stärksten (Chavarren & Calbet 1999; grob
     * 0,2–0,3 % je rpm). Ein Kraftausdauer-Block mit 60 rpm ließe die Effizienz sonst besser
     * aussehen, ein Block mit bewusst hoher Frequenz schlechter, ohne dass sich an der Form
     * etwas geändert hätte. Geschätzt wird e nur ZUSAMMEN mit dem Fensterterm und nur bei
     * genügend Einheiten und Streuung; sonst bleibt die Kadenz unbereinigt und wird als
     * solche ausgewiesen.
     */
    private fun efficiency(nowP: List<EfPoint>, prevP: List<EfPoint>, pp: ScoringParams.ProgressionParams): EfResult {
        var now = nowP; var prev = prevP
        val all = now + prev
        /* Der Rollen-Versatz lässt sich nur schätzen, wenn BEIDE Umgebungen in BEIDEN
           Fenstern vorkommen. Fällt die Umgebung mit dem Zeitraum zusammen (vorher Straße,
           jetzt Rolle), wären Versatz und echte Veränderung nicht zu trennen — dann wird
           nur die Umgebung verglichen, die in beiden Fenstern vorliegt. */
        fun both(trainer: Boolean) = now.count { it.trainer == trainer } >= 2 && prev.count { it.trainer == trainer } >= 2
        val env = when {
            both(true) && both(false) -> EfEnvironment.MIXED_ADJUSTED
            both(false) -> EfEnvironment.OUTDOOR
            both(true) -> EfEnvironment.INDOOR
            all.all { !it.trainer } -> EfEnvironment.OUTDOOR
            all.all { it.trainer } -> EfEnvironment.INDOOR
            else -> EfEnvironment.MIXED_RAW
        }
        if (env == EfEnvironment.OUTDOOR || env == EfEnvironment.INDOOR) {
            val keepTrainer = env == EfEnvironment.INDOOR
            now = now.filter { it.trainer == keepTrainer }; prev = prev.filter { it.trainer == keepTrainer }
        }
        val pooled = now + prev
        var adj: (EfPoint) -> Double = { it.y }
        var adjusted = false
        var cadenceAdjusted = false
        if (pooled.size >= 4) {
            val n = pooled.size
            val mx = pooled.map { it.x }.average()
            val x = DoubleArray(n) { pooled[it].x }
            val t = DoubleArray(n) { if (pooled[it].trainer) 1.0 else 0.0 }
            val w = DoubleArray(n) { if (it < now.size) 1.0 else 0.0 }      // pooled = now + prev
            val y = DoubleArray(n) { pooled[it].y }
            /* Ohne Streuung der Intensität bleibt nur der Rollen-Versatz zu schätzen. */
            val useX = x.sumOf { (it - mx) * (it - mx) } > 1e-9
            val useT = env == EfEnvironment.MIXED_ADJUSTED && n >= 5
            val cads = pooled.mapNotNull { it.cad }
            val useCad = cads.size == n && n >= pp.efCadenceMinN && (Stats.sampleSd(cads) ?: 0.0) >= pp.efCadenceMinSd
            val mCad = if (useCad) cads.average() else 0.0
            val cad = DoubleArray(n) { pooled[it].cad ?: 0.0 }

            /** Steigung b, Rollen-Versatz c und Kadenz-Steigung e; null, wenn nicht schätzbar oder unplausibel. */
            fun fit(withWindow: Boolean, withCadence: Boolean): Triple<Double, Double, Double>? {
                val beta = leastSquares(buildList {
                    if (withWindow) add(w); if (useT) add(t); if (withCadence) add(cad); if (useX) add(x)
                }, y) ?: return null
                var i = if (withWindow) 1 else 0
                val c = if (useT) beta[i++] else 0.0
                val e = if (withCadence) beta[i++] else 0.0
                val b = if (useX) beta[i] else 0.0
                // Plausibilität: NP/HF 1,5–2,0, IF 0,6–0,85; Rollen-Versatz höchstens ±1; Kadenz wenige Promille je rpm
                return if (b.isFinite() && abs(b) < 5.0 && c.isFinite() && abs(c) < 1.0 &&
                    e.isFinite() && abs(e) < pp.efCadenceMaxSlope) Triple(b, c, e) else null
            }
            val withCadence = if (useCad) fit(withWindow = true, withCadence = true) else null
            if (withCadence != null) {
                val (b, c, e) = withCadence
                adjusted = true; cadenceAdjusted = true
                adj = { it.y - b * (it.x - mx) - c * (if (it.trainer) 1.0 else 0.0) - e * ((it.cad ?: mCad) - mCad) }
            } else if (useX || useT) (fit(true, false) ?: fit(false, false))?.let { (b, c) ->
                adjusted = true
                adj = { it.y - b * (it.x - mx) - c * (if (it.trainer) 1.0 else 0.0) }
            }
        }
        val nowAdj = now.map(adj); val prevAdj = prev.map(adj)
        val nowVal = Stats.median(nowAdj); val prevVal = Stats.median(prevAdj)
        val delta = if (now.size >= 2 && prev.size >= 2) pct(nowVal, prevVal) else null
        /* Typical Error als relative Streuung der bereinigten Einzelwerte im älteren Fenster;
           der Median ist etwas unschärfer als das Mittel (Faktor ≈ 1,25). */
        val rel = if (prevAdj.size >= 3 && prevVal != null && prevVal > 0) Stats.sampleSd(prevAdj)?.let { it / prevVal * 100 * 1.25 } else null
        return EfResult(nowVal, prevVal, delta, diffBand(rel, now.size, prev.size, pp.minBandEf, pp.bandZ),
            adjusted, if (all.isEmpty()) null else env, now.size, prev.size,
            cadenceAdjusted, Stats.median(now.mapNotNull { it.cad }), Stats.median(prev.mapNotNull { it.cad }))
    }

    fun analyze(
        wellness: List<WellnessDay>, sessions: List<Session>, cfg: AnalysisConfig,
        today: LocalDate, scan: TorqueScan? = null,
    ): Progression {
        val p = cfg.params
        val pp = p.progression
        val win = cfg.windowDays
        val confounded = cfg.confoundedDays
        val dayIdx = HashMap<String, Int>()
        fun idxOf(date: String): Int = dayIdx.getOrPut(date) { Stats.daysBefore(date, today) ?: Int.MIN_VALUE }
        fun inWin(date: String, from: Int, to: Int): Boolean { val a = idxOf(date); return a in from until to }

        val bikes = sessions.filter { it.type in Zones.CYCLING }
        val hrCeiling = EffortQuality.hrCeiling(bikes, p)

        /** Gleichmäßige Fahrt: höchstens ein kleiner Anteil der Zonenzeit ab Z4 (ohne Zonendaten nicht prüfbar). */
        fun steady(s: Session): Boolean {
            if (!s.hasZones) return true
            val total = Zones.secondsWhere(s.zoneSeconds) { true }
            return total <= 0 || Zones.secondsWhere(s.zoneSeconds) { it >= 4 }.toDouble() / total <= pp.steadyMaxZ4Share
        }

        // ---- 1) Leistung: bestes eFTP je Fenster ----
        var eNow = 0.0; var ePrev = 0.0; var eNowAt: Int? = null; var ePrevAt: Int? = null
        var eftpCount = 0
        bikes.forEach { s ->
            val e = s.eftp ?: return@forEach
            if (inWin(s.localDate, 0, win)) { eftpCount++; if (e > eNow) { eNow = e; eNowAt = idxOf(s.localDate) } }
            else if (inWin(s.localDate, win, 2 * win)) { eftpCount++; if (e > ePrev) { ePrev = e; ePrevAt = idxOf(s.localDate) } }
        }
        /* Trennschärfe der Maximum-Statistik: der zeitliche Abstand der Bestwerte zweier
           benachbarter Fenster kann zwischen zwei Tagen und der doppelten Fensterlänge
           liegen. Liegen beide nah an der gemeinsamen Grenze, wird die Differenz
           systematisch zu klein — der Fehler ist konservativ, gehört aber ausgewiesen. */
        val eftpSep = if (eNowAt != null && ePrevAt != null) abs(ePrevAt!! - eNowAt!!) else null

        /* Ein eFTP-RÜCKGANG ist nur dann eine Aussage, wenn im aktuellen Fenster überhaupt
           ein Antritt lag, der eFTP hätte setzen können — intervals.icu hebt den Wert nur
           bei maximalen Antritten an und lässt ihn sonst zerfallen. */
        val eftpAttemptNow = bikes.any { inWin(it.localDate, 0, win) && EffortQuality.canSetEftp(it, hrCeiling, p) }
        /* Spiegelbildlich ist ein ANSTIEG nur dann eine Aussage, wenn der ältere Wert eine echte Grenze
           war: ohne Maximalversuch im älteren Fenster kennt niemand die damalige Leistungsfähigkeit —
           ein höherer Wert zeigt dann nur, dass der Plan jetzt andere Intervalle enthält. */
        val eftpAttemptPrev = bikes.any { inWin(it.localDate, win, 2 * win) && EffortQuality.canSetEftp(it, hrCeiling, p) }
        /* Letzter Leistungstest in den geladenen Daten — Grundlage des Testhinweises. */
        val lastTestAgo = bikes.filter { EffortQuality.canSetEftp(it, hrCeiling, p) }
            .mapNotNull { Stats.daysBefore(it.localDate, today)?.takeIf { d -> d >= 0 } }.minOrNull()
        val historyDays = bikes.mapNotNull { Stats.daysBefore(it.localDate, today) }.maxOrNull()

        // ---- 2) Aerobe Effizienz: NP/HF bei aeroben Einheiten, um die Intensität bereinigt ----
        /* NP/HF wächst innerhalb des aeroben Bandes mit der Intensität. Deshalb wird die
           Intensität nicht nur gefiltert, sondern herausgerechnet. */
        val efNowP = mutableListOf<EfPoint>()
        val efPrevP = mutableListOf<EfPoint>()
        var diag = ProgressionDiag(rides = bikes.size)
        bikes.forEach { s ->
            val cur = inWin(s.localDate, 0, win); val prv = inWin(s.localDate, win, 2 * win)
            if (!cur && !prv) return@forEach
            diag = diag.copy(ridesInWindow = diag.ridesInWindow + 1)
            val np = s.normalizedPower; val hr = s.avgHeartRate
            if (np == null || hr == null || hr < 60) return@forEach
            diag = diag.copy(withPowerHr = diag.withPowerHr + 1)
            if (s.movingTimeSec < 1800) return@forEach
            diag = diag.copy(longEnough = diag.longEnough + 1)
            val inten = s.intensity ?: 0.0
            if (inten > pp.efIntensityMax || inten < pp.efIntensityMin) return@forEach   // keine Rollerei, kein Rennen
            if (!steady(s)) return@forEach                                               // keine Intervalle
            diag = diag.copy(aerobic = diag.aerobic + 1)
            val point = EfPoint(inten, np / hr, s.trainer, s.avgCadence)
            if (cur) efNowP += point else efPrevP += point
        }
        diag = diag.copy(eftpValues = eftpCount)

        val ef = efficiency(efNowP, efPrevP, pp)
        val efNowVal = ef.now; val efPrevVal = ef.prev
        val efDelta = ef.deltaPct

        // ---- 2b) Aerobe Entkopplung (Pw:Hr nach Friel): fallend ist gut ----
        val dcNow = mutableListOf<Double>(); val dcPrev = mutableListOf<Double>()
        bikes.forEach { s ->
            val v = s.decoupling ?: return@forEach
            if (s.movingTimeSec < 3600) return@forEach
            if ((s.intensity ?: 0.0) > pp.efIntensityMax || !steady(s)) return@forEach
            if (inWin(s.localDate, 0, win)) dcNow += v else if (inWin(s.localDate, win, 2 * win)) dcPrev += v
        }
        val decNow = Stats.median(dcNow); val decPrev = Stats.median(dcPrev)
        // absolute Differenz in Prozentpunkten (Decoupling ist selbst schon eine Prozentzahl)
        val decDelta = if (dcNow.size >= 2 && dcPrev.size >= 2 && decNow != null && decPrev != null) decNow - decPrev else null
        // Streuung in Prozentpunkten; Median statt Mittel → Faktor ≈ 1,25
        val decBand = diffBand(if (dcPrev.size >= 3) Stats.sampleSd(dcPrev)?.times(1.25) else null,
            dcNow.size, dcPrev.size, pp.minBandDecPp, pp.bandZ)
        /* Maxima (eFTP, Kraftdauern) haben keine Stichprobe, aus der sich eine Streuung
           schätzen ließe: ein Bestwert je Fenster. Ihr Band ist deshalb die typische
           Streuung eines Einzelbestwerts, für die Differenz zweier Fenster × √2. */
        val maxStatBand = pp.bandZ * pp.maxStatNoisePct * kotlin.math.sqrt(2.0)

        // ---- 2c) Kraft: Leistung bei konditionierter Trittfrequenz, je Dauer getrennt ----
        val durations = Streams.DURATIONS.map { key ->
            var now = 0; var prev = 0; var nNow = 0; var nPrev = 0
            var aNow = 0; var aPrev = 0
            var nowAt: Int? = null; var prevAt: Int? = null
            bikes.forEach { s ->
                val t = s.torque ?: return@forEach
                val cur = inWin(s.localDate, 0, win); val prv = inWin(s.localDate, win, 2 * win)
                if (!cur && !prv) return@forEach
                val v = when (key) { DurationKey.D60 -> t.d60; DurationKey.D300 -> t.d300; DurationKey.D600 -> t.d600 }
                val c = when (key) { DurationKey.D60 -> t.n60; DurationKey.D300 -> t.n300; DurationKey.D600 -> t.n600 }
                val attempt = EffortQuality.maxEffortPossible(s) && EffortQuality.isAttempt(t, key, hrCeiling, p)
                if (cur) { if (v != null && v > now) { now = v; nowAt = idxOf(s.localDate) }; nNow += c; if (attempt) aNow++ }
                else { if (v != null && v > prev) { prev = v; prevAt = idxOf(s.localDate) }; nPrev += c; if (attempt) aPrev++ }
            }
            /* Ein Maximum belegt eine UNTERE SCHRANKE der Leistungsfähigkeit. Ein Vergleich zweier
               Maxima sagt deshalb nur etwas, wenn die Seite, an der er hängt, eine echte Grenze war:
               ein RÜCKGANG braucht einen Maximalversuch im aktuellen Zeitraum (sonst wurde die
               Dauer diesmal nur nicht maximal gefahren), ein ANSTIEG einen im älteren (sonst war der
               alte Wert keine Grenze, und der höhere zeigt nur andere Intervalle im Plan). Bis
               Dezember 2026 zählte ein Anstieg immer — an echten Daten trugen so in einer reinen
               Planphase 17 von 34 positiven Urteilen allein Kraftwerte ohne jeden Maximalversuch. */
            val raw = if (now > 0 && prev > 0) pct(now.toDouble(), prev.toDouble()) else null
            val suppress = raw != null && raw < 0 && aNow == 0
            val suppressRise = raw != null && raw > 0 && aPrev == 0
            DurationProgress(
                key = key,
                now = now.takeIf { it > 0 }, prev = prev.takeIf { it > 0 },
                band = maxOf(pp.minBandDuration, maxStatBand),
                nNow = nNow, nPrev = nPrev,
                deltaPct = if (suppress || suppressRise) null else raw,
                // „°" in der Anzeige: in einem der Zeiträume fehlt ein Maximalversuch
                thin = aNow == 0 || aPrev == 0,
                separationDays = if (nowAt != null && prevAt != null) abs(prevAt!! - nowAt!!) else null,
                attemptsNow = aNow, attemptsPrev = aPrev, suppressedNoAttempt = suppress,
                suppressedNoPrevAttempt = suppressRise,
            )
        }

        val lcEfN = mutableListOf<Double>(); val lcEfP = mutableListOf<Double>()
        var tqN = 0.0; var tqP = 0.0
        bikes.forEach { s ->
            val t = s.torque ?: return@forEach
            val cur = inWin(s.localDate, 0, win); val prv = inWin(s.localDate, win, 2 * win)
            if (!cur && !prv) return@forEach
            t.efficiency?.let { if (cur) lcEfN += it else lcEfP += it }
            t.peakTorque30s?.let { if (cur) { if (it > tqN) tqN = it } else { if (it > tqP) tqP = it } }
        }
        val lcEfDelta = if (lcEfN.isNotEmpty() && lcEfP.isNotEmpty()) pct(Stats.median(lcEfN), Stats.median(lcEfP)) else null
        val lcEfBand = diffBand(Stats.median(lcEfP)?.let { m ->
            if (lcEfP.size >= 3 && m > 0) Stats.sampleSd(lcEfP)?.let { it / m * 100 * 1.25 } else null
        }, lcEfN.size, lcEfP.size, pp.minBandLcEf, pp.bandZ)
        val lcEfThin = !(lcEfN.size >= 2 && lcEfP.size >= 2)

        // ---- 2d) Puls bei gleicher Leistung (submaximal) ----
        /* Gerade in Phasen ohne Maximaltest (Winter, strukturierter Plan) misst dieser Marker: gleiche
           Leistung, weniger Puls = bessere aerobe Fitness (Buchheit 2014; Lamberts 2009). Verglichen
           werden gleichmäßige Blöcke gleicher Leistung (±3 %) aus beiden Fenstern, getrennt nach
           Rolle und Straße, nur im submaximalen Pulsbereich und aus der ersten Fahrtstunde und halben
           (spätere Blöcke tragen die Drift langer Einheiten). Als Rauschen gilt die Streuung zwischen
           Blöcken gleicher Leistung aus verschiedenen Einheiten des älteren Fensters; weil Blöcke
           einer Einheit nicht unabhängig sind, zählt für den Standardfehler die Zahl der Einheiten.
           Einschränkung (Buchheit): ein niedrigerer Puls kann auch Ermüdung bedeuten — deshalb nur im
           Verbund mit den anderen Markern und derselben Familie wie die aerobe Effizienz. */
        val hrp: HrAtPower? = run {
            data class B(val w: Int, val hr: Int, val sid: String, val indoor: Boolean)
            val lo = hrCeiling?.let { pp.hrpHrLow * it }; val hi = hrCeiling?.let { pp.hrpHrHigh * it }
            fun blocksOf(from: Int, to: Int) = bikes.filter { inWin(it.localDate, from, to) && it.localDate !in confounded }
                .flatMap { s ->
                    s.torque?.blocks.orEmpty().filter { b ->
                        b.startMin <= pp.hrpMaxStartMin && (lo == null || hi == null || b.hr.toDouble() in lo..hi)
                    }.map { B(it.watts, it.hr, s.id, s.trainer) }
                }
            val nowB = blocksOf(0, win); val prevB = blocksOf(win, 2 * win)
            fun estimate(indoor: Boolean): HrAtPower? {
                val n = nowB.filter { it.indoor == indoor }; val pv = prevB.filter { it.indoor == indoor }
                val diffs = mutableListOf<Double>(); val hrN = mutableListOf<Double>(); val hrP = mutableListOf<Double>()
                val ws = mutableListOf<Double>(); val sessN = HashSet<String>(); val sessP = HashSet<String>()
                n.forEach { b ->
                    val m = pv.filter { abs(it.w - b.w) <= pp.hrpWattTol * b.w }
                    if (m.isEmpty()) return@forEach
                    val mh = Stats.median(m.map { it.hr.toDouble() }) ?: return@forEach
                    diffs += b.hr - mh; hrN += b.hr.toDouble(); hrP += mh; ws += b.w.toDouble()
                    sessN += b.sid; m.forEach { sessP += it.sid }
                }
                if (diffs.size < pp.hrpMinBlocks || sessN.size < 2 || sessP.size < 2) return null
                val noise = mutableListOf<Double>()
                for (i in pv.indices) for (j in i + 1 until pv.size) {
                    val a = pv[i]; val c = pv[j]
                    if (a.sid != c.sid && abs(a.w - c.w) <= pp.hrpWattTol * a.w) noise += (a.hr - c.hr).toDouble()
                }
                val hp = hrP.average()
                val d = Stats.median(diffs) ?: return null
                val se = (if (noise.size >= 3) Stats.sampleSd(noise) else null)?.let { 1.25 * it / kotlin.math.sqrt(sessN.size.toDouble()) }
                val band = maxOf(pp.minBandHrp, se?.let { pp.bandZ * it / hp * 100 } ?: 2 * pp.minBandHrp)
                return HrAtPower(Stats.median(ws)!!.roundToInt(), hrN.average(), hp, d, -d / hp * 100, band,
                    diffs.size, sessN.size, sessP.size, indoor)
            }
            listOfNotNull(estimate(true), estimate(false)).maxByOrNull { it.blocksNow }
        }

        // ---- 3) Belastung: CTL-Trend, Rampe, Deload ----
        val wByDate = wellness.associateBy { it.date }
        fun ctlNear(back: Int): Double? {
            for (off in listOf(0, 1, -1, 2, -2, 3, -3)) {
                val k = back + off; if (k < 0) continue
                wByDate[today.minusDays(k.toLong()).toString()]?.ctl?.let { return it }
            }
            return null
        }
        /* CTL zum Ende des VORTAGS: die heutige Zeile enthält bei intervals.icu die geplante Einheit
           (Prognose) bzw. nach dem Hochladen die heutige — beides gehört nicht in den Vergleich. */
        val ctlNow = ctlNear(1); val ctlPrev = ctlNear(win + 1)
        val loadByDay = DayLoads.byDate(wellness, sessions, today)
        fun weekLoad(from: Int, to: Int): Double {
            var s = 0.0; for (i in from until to) s += loadByDay[today.minusDays(i.toLong()).toString()] ?: 0.0
            return s
        }
        /* Die sieben ABGESCHLOSSENEN Tage gegen die vier Wochen davor. Mit dem heutigen Tag
           stünden morgens sechs Trainingstage gegen sieben — eine normale Woche sähe
           regelmäßig wie eine Entlastungswoche aus. */
        val week0 = weekLoad(1, 8); val week4avg = weekLoad(8, 36) / 4
        val deload = week4avg > 0 && week0 < 0.7 * week4avg

        // ---- 4) Intensitätsverteilung 28 Tage ----
        var z12 = 0; var z3 = 0; var z4p = 0
        bikes.forEach { s ->
            if (!s.hasZones || !inWin(s.localDate, 0, 28)) return@forEach
            z12 += Zones.secondsWhere(s.zoneSeconds) { it <= 2 }
            z3 += Zones.secondsWhere(s.zoneSeconds) { it == 3 }
            z4p += Zones.secondsWhere(s.zoneSeconds) { it >= 4 }
        }
        val zTot = z12 + z3 + z4p

        // ---- 5) HRV-Chronik: 28 Tage gegen die 28 davor ----
        val lnNow = mutableListOf<Double>(); val lnPrev = mutableListOf<Double>()
        wellness.forEach { d ->
            val v = Stats.valid(d.hrv) ?: return@forEach
            if (d.date in confounded) return@forEach
            val a = idxOf(d.date)
            if (a in 0..27) lnNow += ln(v) else if (a in 28..55) lnPrev += ln(v)
        }
        val hrvChronNow = if (lnNow.size >= 10) exp(lnNow.average()) else null
        val hrvChronPrev = if (lnPrev.size >= 10) exp(lnPrev.average()) else null
        /* Rauschband wie bei den übrigen Markern: Standardfehler der Differenz zweier
           Fenstermittel. Eine SD in Ln-Einheiten ist näherungsweise die relative Streuung in
           Prozent. Die frühere feste Schwelle von 3 % entsprach etwa EINEM Standardfehler. */
        val hrvChronBand = diffBand(Stats.sampleSd(lnPrev)?.times(100), lnNow.size, lnPrev.size,
            pp.minBandHrvChron, pp.bandZ)

        // ---- Verdikt ----
        val dose = pct(ctlNow, ctlPrev)?.let { if (it > 3) 1 else if (it < -3) -1 else 0 }

        /* Antwortseite MEHRGLEISIG und bewusst NICHT nur als Mittelwert. Als „Plateau" gilt
           auch, wenn nur EIN Marker knapp über seinem Rauschband liegt (WEAK_SINGLE): bei sieben
           gleichzeitig beobachteten Markern ist das kein Beleg — der Text nennt den Marker. */
        val eftpRaw = pct(if (eNow > 0) eNow else null, if (ePrev > 0) ePrev else null)
        val eftpSuppressed = eftpRaw != null && eftpRaw < 0 && !eftpAttemptNow
        val eftpRiseSuppressed = eftpRaw != null && eftpRaw > 0 && !eftpAttemptPrev
        val eftpDelta = if (eftpSuppressed || eftpRiseSuppressed) null else eftpRaw

        val eftpBand = maxOf(pp.minBandEftp, maxStatBand)
        val markers = mutableListOf<MarkerDelta>()
        eftpDelta?.let { markers += MarkerDelta(Marker.EFTP, it, eftpBand) }
        efDelta?.let { markers += MarkerDelta(Marker.AEROBIC_EF, it, ef.band) }
        /* Entkopplung ohne Verstärkungsfaktor: ein Prozentpunkt zählt wie ein Prozent. */
        decDelta?.let { markers += MarkerDelta(Marker.DECOUPLING, -it, decBand) }             // fallend = gut
        durations.forEach { d -> d.deltaPct?.let { markers += MarkerDelta(Marker.of(d.key), it, d.band) } }
        if (!lcEfThin && lcEfDelta != null) markers += MarkerDelta(Marker.LC_EFFICIENCY, lcEfDelta, lcEfBand)
        hrp?.let { markers += MarkerDelta(Marker.HR_AT_POWER, it.deltaPct, it.band) }

        val noAttempt = durations.filter { it.suppressedNoAttempt || it.suppressedNoPrevAttempt }.map { Marker.of(it.key) } +
            (if (eftpSuppressed || eftpRiseSuppressed) listOf(Marker.EFTP) else emptyList())

        /* KONSENS statt „einer reicht". Jeder Marker wird gegen SEIN Rauschband gelesen.
           Ein Verdikt trägt erst, wenn mindestens zwei UNABHÄNGIGE Marker-Familien
           gleichgerichtet über ihrem Band liegen oder ein Marker weit darüber (doppeltes
           Band) — und nichts dagegen spricht. Mit sieben verrauschten Markern bewegt sich
           sonst fast immer irgendeiner, und korrelierte Marker (1, 5 und 10 min aus denselben
           Einheiten) würden denselben Zufall mehrfach zählen. */
        val up = markers.filter { it.deltaPct > it.band }
        val down = markers.filter { it.deltaPct < -it.band }
        val upFamilies = up.map { it.marker.family }.distinct().size
        val downFamilies = down.map { it.marker.family }.distinct().size
        val strongUp = up.any { it.deltaPct > pp.strongFactor * it.band }
        val strongDown = down.any { it.deltaPct < -pp.strongFactor * it.band }
        /* Bilanz in Rauschband-Einheiten, erst je Familie gemittelt und dann über die Familien —
           dieselbe Logik wie beim Konsens. Über alle Marker gemittelt, wogen die vier
           Kraftmarker vierfach und überstimmten Effizienz und Entkopplung allein durch ihre Zahl. */
        val balance = if (markers.isEmpty()) 0.0 else
            markers.groupBy { it.marker.family }.values.map { fam -> fam.map { it.deltaPct / it.band }.average() }.average()
        var basis = ResponseBasis.NONE
        var weak: Marker? = null
        val rsp: Int? = when {
            markers.isEmpty() -> null
            up.isNotEmpty() && down.isNotEmpty() -> {
                basis = ResponseBasis.BALANCE
                if (balance > 1) 1 else if (balance < -1) -1 else 0
            }
            upFamilies >= pp.consensusMin -> { basis = ResponseBasis.CONSENSUS; 1 }
            downFamilies >= pp.consensusMin -> { basis = ResponseBasis.CONSENSUS; -1 }
            strongUp -> { basis = ResponseBasis.STRONG_SINGLE; 1 }
            strongDown -> { basis = ResponseBasis.STRONG_SINGLE; -1 }
            up.isNotEmpty() || down.isNotEmpty() -> { basis = ResponseBasis.WEAK_SINGLE; weak = (up + down).first().marker; 0 }
            else -> { basis = ResponseBasis.FLAT; 0 }
        }

        val verdict = when {
            dose == null || rsp == null -> ProgressionVerdict.INSUFFICIENT
            dose >= 0 && rsp == 1 -> if (up.size < markers.size) ProgressionVerdict.FOCUSED else ProgressionVerdict.PRODUCTIVE
            dose == 1 && rsp == 0 -> ProgressionVerdict.STIMULUS_PENDING
            dose == 1 && rsp == -1 -> ProgressionVerdict.LOAD_UP_RESPONSE_DOWN
            /* „Entlastung wirkt" nur, wenn die Antwort wirklich steigt. Geringere Last bei
               unveränderten Markern ist kein Wirkungsnachweis — an echten Daten stand das
               Urteil sonst an jedem zweiten Tag, in 300 von 326 Fällen ohne messbare Antwort. */
            dose == -1 && rsp == 1 -> ProgressionVerdict.DELOAD_WORKS
            dose == -1 && rsp == 0 -> ProgressionVerdict.LOAD_DOWN_HOLDING
            dose == -1 && rsp == -1 -> ProgressionVerdict.DETRAINING
            /* Gleiche Last, fallende Antwort: kein Plateau, sondern das Warnsignal schlechthin
               (fehlende Erholung, Infekt, Energiemangel). */
            dose == 0 && rsp == -1 -> ProgressionVerdict.RESPONSE_DOWN
            else -> ProgressionVerdict.PLATEAU
        }
        val chronDelta = pct(hrvChronNow, hrvChronPrev)

        // ---- Körpergewicht: relative Leistung und Verlustgeschwindigkeit (nur Anzeige und Hinweis) ----
        val weight = BodyWeight.analyze(wellness, today, p.weight)
        val weightNow = BodyWeight.medianIn(wellness, today, 0, win, p.weight)
        val weightPrev = BodyWeight.medianIn(wellness, today, win, 2 * win, p.weight)
        fun perKg(watts: Double, kg: Double?) = if (watts > 0 && kg != null && kg > 0) watts / kg else null

        return Progression(
            ok = true, windowDays = win, verdict = verdict, dose = dose, response = rsp,
            hrvChronWarning = chronDelta != null && dose == 1 && chronDelta < -hrvChronBand,
            hrvChronBand = hrvChronBand,
            responseBasis = basis, weakMarker = weak,
            eftpBand = eftpBand, efBand = ef.band, decBand = decBand, lcEfBand = lcEfBand,
            efEnvironment = ef.environment,
            eftpNow = eNow.takeIf { it > 0 }?.roundToInt(), eftpPrev = ePrev.takeIf { it > 0 }?.roundToInt(),
            eftpDeltaPct = eftpDelta,
            eftpSeparationDays = eftpSep,
            eftpSuppressedNoAttempt = eftpSuppressed, eftpSuppressedNoPrevAttempt = eftpRiseSuppressed,
            efNow = efNowVal, efPrev = efPrevVal, efDeltaPct = efDelta,
            efN = ef.nNow, efNPrev = ef.nPrev, efIntensityAdjusted = ef.adjusted,
            efCadenceAdjusted = ef.cadenceAdjusted, efCadNow = ef.cadNow, efCadPrev = ef.cadPrev,
            ctlNow = ctlNow, ctlPrev = ctlPrev, ctlDeltaPct = pct(ctlNow, ctlPrev),
            rampPerWeek = if (ctlNow != null && ctlPrev != null) (ctlNow - ctlPrev) / (win / 7.0) else null,
            deloadNow = deload,
            share12 = if (zTot > 0) z12 * 100.0 / zTot else null,
            share3 = if (zTot > 0) z3 * 100.0 / zTot else null,
            share4 = if (zTot > 0) z4p * 100.0 / zTot else null,
            zoneHours = if (zTot > 0) zTot / 3600.0 else null,
            hrvChronNow = hrvChronNow, hrvChronPrev = hrvChronPrev, hrvChronDeltaPct = chronDelta,
            decNow = decNow, decPrev = decPrev, decDeltaPp = decDelta,
            decN = dcNow.size, decNPrev = dcPrev.size,
            durations = durations,
            lcEfNow = Stats.median(lcEfN), lcEfPrev = Stats.median(lcEfP), lcEfDeltaPct = lcEfDelta,
            lcEfN = lcEfN.size, lcEfNPrev = lcEfP.size, lcEfThin = lcEfThin,
            peakTorqueNow = tqN.takeIf { it > 0 }, peakTorquePrev = tqP.takeIf { it > 0 },
            weightNow = weightNow, weightPrev = weightPrev,
            eftpPerKgNow = perKg(eNow, weightNow), eftpPerKgPrev = perKg(ePrev, weightPrev),
            weightTrendKgPerWeek = weight?.trendKgPerWeek, weightTrendPctPerWeek = weight?.trendPctPerWeek,
            weightLossFast = weight?.fastLoss == true,
            markersUsed = markers.map { it.marker }, drivers = up.map { it.marker }, decliners = down.map { it.marker },
            noAttemptMarkers = noAttempt,
            daysSinceTest = lastTestAgo, historyDays = historyDays, hrAtPower = hrp,
            diag = diag, torqueScan = scan,
        )
    }
}
