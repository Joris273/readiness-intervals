package com.readiness.app.repo

import com.readiness.app.data.AppLog
import com.readiness.app.data.IcuException
import com.readiness.app.data.RawBundle
import com.readiness.app.data.RideDto
import com.readiness.app.data.Vo2maxEntry
import com.readiness.app.data.Vo2maxStore
import com.readiness.app.data.parseIso
import com.readiness.app.domain.CyclingVo2max
import com.readiness.app.domain.Vo2maxResult
import com.readiness.app.domain.Vo2maxRide
import com.readiness.app.domain.Vo2maxStatus
import com.readiness.app.domain.Zones
import java.io.IOException
import java.time.LocalDate

/**
 * Rad-VO2max: neue Fahrten finden, je Fahrt EINMAL auswerten, Ergebnis dauerhaft merken.
 *
 * Eigener Weg neben Kraftdaten und Zustandsscore. Fällt hier etwas aus, bleibt alles andere davon
 * unberührt; umgekehrt geht nichts von hier in den Score ein.
 *
 * WENIGE ABRUFE. Ob es neue Fahrten gibt, sagt der ohnehin vorhandene Rohdaten-Abruf. Nur dann wird
 * die Fahrtenliste mit Gewicht, HFmax und Herkunft geholt (eine Anfrage) und je Fahrt der Stream
 * (eine Anfrage, danach nie wieder). Beim ersten Start sind das die letzten zwölf Monate, in
 * kleinen Schritten und neueste Fahrten zuerst: der aktuelle Wert steht damit nach wenigen Sekunden,
 * der Verlauf füllt sich nach hinten auf.
 */
class Vo2maxRepository(
    /** Radfahrten eines Zeitraums; wirft bei Fehlschlag. */
    private val list: (oldest: String, newest: String) -> List<RideDto>,
    /** Sekundendaten einer Fahrt; wirft bei Fehlschlag. */
    private val streams: (activityId: String) -> Map<String, List<Double?>>,
    /** Ungekappter Puls (`raw_heartrate`) einer Fahrt; wirft bei Fehlschlag. */
    private val rawHeartRate: (activityId: String) -> Map<String, List<Double?>>,
    private val store: Vo2maxStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /** Gefundene, noch nicht ausgewertete Fahrten, neueste zuerst. */
    private var open: List<RideDto> = emptyList()
    /** Aktivitäten aus den Rohdaten, die laut Fahrtenliste keine Radfahrten sind. */
    private val ignored = HashSet<String>()
    /** Einzelne Fahrten, deren Abruf gescheitert ist, mit Zeitpunkt. */
    private val failedAt = HashMap<String, Long>()
    /** Kein Netz, Drosselung oder abgelehnter Schlüssel: bis dahin ist jeder weitere Abruf zwecklos. */
    private var pausedUntil = 0L

    /** Kontowechsel: auch der Arbeitsspeicher gehört dem alten Konto. */
    fun reset() {
        open = emptyList(); ignored.clear(); failedAt.clear(); pausedUntil = 0L
        store.clear()
    }

    /** Neuer Schlüssel für dasselbe Konto: eine Pause wegen des abgelehnten alten gilt nicht mehr. */
    fun resume() { pausedUntil = 0L }

    /**
     * @param open noch offene Fahrten; 0 = fertig oder vorläufig nichts möglich
     * @param changed der gespeicherte Stand ist ein anderer als vorher — nur dann lohnt eine neue Anzeige
     */
    data class Step(val open: Int, val changed: Boolean)

    /** Ein Schritt: höchstens [budget] Streams holen und auswerten. */
    fun step(bundle: RawBundle, today: LocalDate, budget: Int): Step {
        if (nowMs() < pausedUntil) return Step(0, false)
        if (open.isEmpty()) {
            open = try { findOpen(bundle, today) } catch (e: Exception) {
                AppLog.w("Fahrtenliste für die VO2max fehlgeschlagen: ${e.message}", e)
                pause(e)
                return Step(0, false)
            }
            if (open.isEmpty()) return Step(0, finish())
        }

        val done = HashMap<String, Vo2maxEntry>(); val rest = ArrayList<RideDto>()
        var left = budget; var stopped = false; var errors = 0
        for (r in open) {
            if (stopped) { rest += r; continue }
            val kg = weightAt(r, bundle); val hrMax = maxHrOf(r, bundle)
            val without = statusWithoutStream(r, kg, hrMax)
            // Fehlt noch das Gewicht, kommt die Fahrt ohnehin wieder an die Reihe: erst dann den Puls prüfen
            val atLimit = without !in RECHECK && reachesMaxHr(r, hrMax)
            if (without != null && !atLimit) { done[r.id] = entry(r, without, kg, hrMax); continue }
            if (left == 0) { rest += r; continue }
            left--
            try {
                val e = if (without != null) entry(r, without, kg, hrMax) else evaluate(r, streams(r.id), kg!!, hrMax!!)
                done[r.id] = if (atLimit) e.copy(top = uncappedPeak(r.id)) else e
                errors = 0
            } catch (e: Exception) {
                /* FEHLSCHLAG IST KEIN ERGEBNIS (wie im Kraft-Cache). Nur „gibt es nicht“ ist endgültig;
                   alles andere bleibt ohne Eintrag und kommt später erneut an die Reihe. */
                AppLog.w("Stream ${r.id} für die VO2max fehlgeschlagen: ${e.message}", e)
                val code = (e as? IcuException)?.code
                when {
                    code == 404 || code == 410 -> done[r.id] = entry(r, Vo2maxStatus.NO_STREAM, kg, hrMax)
                    e is IOException || code == 429 || code == 401 -> { rest += r; pause(e); stopped = true }
                    else -> {
                        failedAt[r.id] = nowMs()
                        if (++errors >= MAX_ERRORS) { pause(e); stopped = true }
                    }
                }
            }
        }
        open = rest
        if (done.isNotEmpty()) store.load().let { store.save(it.copy(d = it.d + done)) }
        if (stopped) return Step(0, done.isNotEmpty())
        val finished = open.isEmpty() && finish()
        return Step(open.size, done.isNotEmpty() || finished)
    }

    /** Erster vollständiger Durchgang geschafft. @return true, wenn das neu ist */
    private fun finish(): Boolean {
        val f = store.load()
        if (!f.complete) store.save(f.copy(complete = true))
        return !f.complete
    }

    private fun pause(e: Exception) {
        pausedUntil = nowMs() + if (e is IOException) OFFLINE_PAUSE_MS else ERROR_PAUSE_MS
    }

    // ---------------------------------------------------------------- Fahrten finden

    private fun findOpen(bundle: RawBundle, today: LocalDate): List<RideDto> {
        val f = store.load()
        val from = today.minusDays(CyclingVo2max.HISTORY_DAYS).toString()
        val news = bundle.activities.filter { a ->
            a.id.isNotEmpty() && (a.type == null || a.type in Zones.CYCLING) && (a.startDateLocal?.take(10) ?: "") >= from &&
                a.id !in f.d && a.id !in ignored && !failedRecently(a.id)
        }
        /* Der erste Durchgang ist erst fertig, wenn alle zwölf Monate gesehen sind — nach einem Abbruch
           geht es mit derselben Liste weiter, ausgewertete Fahrten ausgenommen. */
        val oldest = if (!f.complete) from else {
            if (news.isEmpty()) return emptyList()
            /* Bei dieser Gelegenheit auch Fahrten ansehen, denen Gewicht oder HFmax fehlte: beides lässt
               sich in intervals.icu nachtragen. Kostet keine zusätzliche Anfrage. */
            (news.map { it.startDateLocal!!.take(10) } + f.d.values.filter { it.s in RECHECK }.map { it.t.take(10) })
                .filter { it >= from }.min()
        }
        val listed = list(oldest, today.toString())
        val rides = listed.filter { r ->
            r.id.isNotEmpty() && parseIso(r.startDateLocal?.take(10)) != null &&
                (r.type in Zones.CYCLING || (r.type == null && r.fromStrava))
        }
        ignored += news.map { it.id } - rides.mapTo(HashSet()) { it.id }
        return rides.filter { r -> f.d[r.id].let { it == null || it.s in RECHECK } && !failedRecently(r.id) }
            .sortedByDescending { it.startDateLocal }
    }

    private fun failedRecently(id: String) = failedAt[id]?.let { nowMs() - it < RETRY_MS } == true

    // ---------------------------------------------------------------- eine Fahrt

    /** Was schon ohne Sekundendaten feststeht; null = Stream nötig. */
    private fun statusWithoutStream(r: RideDto, kg: Double?, hrMax: Double?): Vo2maxStatus? = when {
        r.fromStrava -> Vo2maxStatus.STRAVA
        !r.hasPower -> Vo2maxStatus.NO_POWER
        (r.averageHeartrate ?: 0.0) <= 0 -> Vo2maxStatus.NO_HR
        hrMax == null -> Vo2maxStatus.NO_MAX_HR
        kg == null -> Vo2maxStatus.NO_WEIGHT
        CyclingVo2max.isHot(r.indoor, r.averageTemp) -> Vo2maxStatus.HOT
        (r.movingTime ?: Double.MAX_VALUE) < CyclingVo2max.SKIP_S + CyclingVo2max.WINDOW_S -> Vo2maxStatus.NO_STEADY
        else -> null
    }

    private fun evaluate(r: RideDto, st: Map<String, List<Double?>>, kg: Double, hrMax: Double): Vo2maxEntry {
        val time = st["time"]; val watts = st["watts"]; val hr = st["heartrate"]
        return when {
            time.isNullOrEmpty() -> entry(r, Vo2maxStatus.NO_STREAM, kg, hrMax)
            watts.isNullOrEmpty() -> entry(r, Vo2maxStatus.NO_POWER, kg, hrMax)
            hr.isNullOrEmpty() -> entry(r, Vo2maxStatus.NO_HR, kg, hrMax)
            else -> {
                val e = CyclingVo2max.estimate(time, watts, hr, hrMax, kg)
                if (e == null) entry(r, Vo2maxStatus.NO_STEADY, kg, hrMax)
                else entry(r, Vo2maxStatus.USED, kg, hrMax).copy(raw = e.raw, n = e.windows, hr = e.hrShare)
            }
        }
    }

    private fun entry(r: RideDto, s: Vo2maxStatus, kg: Double?, hrMax: Double?) =
        Vo2maxEntry(t = r.startDateLocal.orEmpty(), s = s, kg = kg, hm = hrMax,
            top = r.topHr?.takeIf { r.hasPower && hrMax != null && it < hrMax - 1 })

    /**
     * Stößt der Puls an die hinterlegte HFmax? Dann sagt der Höchstwert aus der Fahrtenliste nichts mehr, denn
     * intervals.icu kappt ihn dort. Ein Schlag Abstand, damit auch „gerade erreicht“ sorgfältig geprüft wird.
     *
     * NUR MIT LEISTUNG. Den Pulssensor nennt die API nicht. Fahrten mit Leistungsdaten zeichnet ein Radcomputer oder
     * eine Trainingssoftware mit Brustgurt auf; ohne Leistung misst oft die Uhr am Handgelenk, und die täuscht
     * Spitzen vor, die es nie gab.
     */
    private fun reachesMaxHr(r: RideDto, hrMax: Double?) =
        hrMax != null && !r.fromStrava && r.hasPower && (r.topHr ?: 0.0) >= hrMax - 1

    /** Höchster Puls aus der ungekappten Reihe. Kostet eine eigene Anfrage, aber nur bei Fahrten an der HFmax. */
    private fun uncappedPeak(id: String): Double? = try {
        rawHeartRate(id).let { CyclingVo2max.peakHr(it["time"].orEmpty(), it["raw_heartrate"].orEmpty()) }
    } catch (e: IcuException) {
        if (e.code !in NOT_AVAILABLE) throw e
        AppLog.w("Ungekappter Puls zu $id nicht verfügbar: ${e.message}")
        null
    }

    /** Gewicht zum Datum der Fahrt: Angabe an der Fahrt, ersatzweise der letzte Wellness-Eintrag davor. */
    private fun weightAt(r: RideDto, bundle: RawBundle): Double? {
        r.weight?.takeIf { it in PLAUSIBLE_KG }?.let { return it }
        val date = r.startDateLocal?.take(10) ?: return null
        val from = runCatching { LocalDate.parse(date).minusDays(WEIGHT_MAX_AGE_DAYS).toString() }.getOrNull() ?: return null
        return bundle.wellness.filter { it.id in from..date && (it.weight ?: 0.0) in PLAUSIBLE_KG }.maxByOrNull { it.id }?.weight
    }

    /** HFmax zum Datum der Fahrt: Angabe an der Fahrt, ersatzweise die Rad-Sporteinstellung. */
    private fun maxHrOf(r: RideDto, bundle: RawBundle): Double? = r.maxHr?.takeIf { it in PLAUSIBLE_MAX_HR } ?: currentMaxHr(bundle)

    /** HFmax der Rad-Sporteinstellung, also die heute geltende. */
    private fun currentMaxHr(bundle: RawBundle): Double? =
        bundle.sportSettings.firstOrNull { s -> (s.types ?: listOfNotNull(s.type)).any { it == "Ride" || it == "VirtualRide" } }
            ?.maxHr?.takeIf { it in PLAUSIBLE_MAX_HR }

    // ---------------------------------------------------------------- Ergebnis

    /**
     * Verlauf aus den gespeicherten Auswertungen, ohne Netz.
     *
     * In intervals.icu gelöschte Fahrten zählen nicht mehr mit: innerhalb des Zeitraums, den die
     * Rohdaten abdecken, muss es die Aktivität noch geben. Der Tag des Abrufs ist ausgenommen, denn
     * eine Fahrt kann nach dem Abruf dazugekommen sein.
     */
    fun result(bundle: RawBundle): Vo2maxResult {
        val f = store.load()
        val known = bundle.activities.mapTo(HashSet()) { it.id }
        val from = LocalDate.parse(bundle.day).minusDays(bundle.fetchDays.toLong()).toString()
        val rides = f.d.filter { (id, e) -> e.t.take(10).let { it < from || it >= bundle.day } || id in known }.values
        return CyclingVo2max.result(rides.map { it.toDomain() }, f.complete, open.size, currentMaxHr(bundle))
    }

    companion object {
        /** Nach so vielen Fehlern in Folge liegt es nicht mehr an der einzelnen Fahrt. */
        const val MAX_ERRORS = 3
        const val OFFLINE_PAUSE_MS = 60 * 1000L
        const val ERROR_PAUSE_MS = 15 * 60 * 1000L
        const val RETRY_MS = 6 * 60 * 60 * 1000L
        const val WEIGHT_MAX_AGE_DAYS = 30L
        private val PLAUSIBLE_KG = 30.0..250.0
        private val PLAUSIBLE_MAX_HR = 100.0..230.0
        private val RECHECK = setOf(Vo2maxStatus.NO_WEIGHT, Vo2maxStatus.NO_MAX_HR)
        /** Antworten, nach denen ein zweiter Versuch nichts ändert: Reihe unbekannt oder nicht vorhanden. */
        private val NOT_AVAILABLE = setOf(400, 404, 410, 422)

        fun Vo2maxEntry.toDomain() = Vo2maxRide(start = t, status = s, raw = raw, windows = n, kg = kg, hrMax = hm, topHr = top)
    }
}

/**
 * Die zuletzt geholten Streams. Kraftdaten und VO2max brauchen von einer neuen Fahrt denselben Stream,
 * kurz nacheinander — ohne diesen Zwischenspeicher würde jede neue Fahrt zweimal übertragen.
 */
class RecentStreams(private val capacity: Int = 4, private val fetch: (String) -> Map<String, List<Double?>>) {
    private val cache = object : LinkedHashMap<String, Map<String, List<Double?>>>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Map<String, List<Double?>>>): Boolean = size > capacity
    }

    @Synchronized
    fun get(id: String): Map<String, List<Double?>> = cache[id] ?: fetch(id).also { cache[id] = it }
}
