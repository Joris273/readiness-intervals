package com.readiness.app.repo

import android.content.Context
import com.readiness.app.data.AppLog
import com.readiness.app.data.AthleteClock
import com.readiness.app.data.IcuClient
import com.readiness.app.data.MetaStore
import com.readiness.app.data.RawBundle
import com.readiness.app.data.RawStore
import com.readiness.app.data.ScoreHistory
import com.readiness.app.data.ScoreHistoryStore
import com.readiness.app.data.SecurePrefs
import com.readiness.app.data.Snapshot
import com.readiness.app.data.SnapshotMapper
import com.readiness.app.data.SnapshotStore
import com.readiness.app.data.SubjectiveOverlay
import com.readiness.app.data.SubjectiveRecord
import com.readiness.app.data.TorqueStore
import com.readiness.app.data.Vo2maxStore
import com.readiness.app.R
import com.readiness.app.domain.AnalysisConfig
import com.readiness.app.domain.CyclingVo2max
import com.readiness.app.domain.Session
import com.readiness.app.domain.TorqueScan
import com.readiness.app.domain.ReadinessEngine
import com.readiness.app.domain.ReadinessResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

/**
 * Orchestriert Beschaffung, Auswertung und Zwischenspeicherung.
 *
 * Leitgedanke der Zwischenspeicherung: Rohdaten werden EINMAL je Tag geholt, in voller
 * Tiefe, und danach nur noch neu ausgewertet. Ein Wechsel des Vergleichszeitraums oder
 * ein erneuter App-Start kommt damit ohne Netzabruf aus.
 *
 * NEBENLÄUFIGKEIT. App (Vordergrund-Refresh, Nachladen der Kraftdaten) und WorkManager
 * (Morgenlauf, Widget) greifen auf dieselben Dateien zu. Früher hatte jeder seine eigene
 * Instanz und schrieb per Lesen-Ändern-Schreiben: parallele Läufe überschrieben sich
 * gegenseitig den Kraft-Cache. Deshalb gibt es genau EINE Instanz je Prozess
 * ([RepoProvider]), und alle Läufe sind über einen Mutex serialisiert.
 */
class ReadinessRepository internal constructor(context: Context) {

    private val prefs = SecurePrefs(context)
    private val meta = MetaStore(context)
    private val client = IcuClient { prefs.apiKey to prefs.athlete }
    private val icu = IcuRepository(client, meta)
    private val torqueStore = TorqueStore(context)
    /* Kraftdaten und VO2max teilen sich den Stream einer neuen Fahrt, statt ihn zweimal zu holen. */
    private val recentStreams = RecentStreams { id -> client.streams(id) }
    private val torque = TorqueRepository(recentStreams::get, torqueStore)
    private val vo2max = Vo2maxRepository(client::rides, recentStreams::get, client::rawHeartRate, Vo2maxStore(context))
    private val snapshots = SnapshotStore(context)
    private val rawStore = RawStore(context)
    private val scoreHistory = ScoreHistoryStore(context)
    private val mutex = Mutex()

    /**
     * „Heute“ des Athleten: Kalendertag in der Zeitzone aus dem Athletenprofil, Rückfall auf die
     * Systemzone. Alle Standardwerte der Methoden unten verwenden dies.
     */
    fun athleteToday(): LocalDate = AthleteClock.todayFor(meta.athleteZone)

    /** Zugangsdaten gelten als „Konto“: Einstellungen, die an einem Konto hängen. */
    val settingsLost: Boolean get() = meta.settingsLost || prefs.degraded

    fun acknowledgeSettingsLost() { meta.settingsLost = false }

    /** Tag der letzten „API-Key fehlt“-Meldung — für die einmalige Benachrichtigung je Tag. */
    var keyMissingNotifiedDay: String?
        get() = meta.keyMissingNotifiedDay
        set(v) { meta.keyMissingNotifiedDay = v }

    /** Build-Typ „demo": synthetische Daten ([DemoData]), kein Netzabruf, kein API-Key nötig. */
    val isDemo: Boolean = context.resources.getBoolean(R.bool.demo_mode)

    @Volatile private var memRaw: RawBundle? = null

    companion object {
        /** Rohdaten gelten vier Stunden als aktuell genug. */
        const val MAX_AGE_MS = 4 * 60 * 60 * 1000L
        /**
         * Beim App-Start gilt eine kürzere Frist: wer die App öffnet, will den aktuellen Stand —
         * aber nicht bei jedem Öffnen innerhalb weniger Minuten erneut die volle Historie laden.
         */
        const val START_MAX_AGE_MS = 15 * 60 * 1000L
        /** So lange bleiben eigene Befindens-Einträge lokal (Verlauf auch ohne Netz). */
        const val SUBJECTIVE_KEEP_DAYS = 400L
    }

    val settings: SecurePrefs get() = prefs

    fun cached(): Snapshot? = snapshots.load()
    fun cacheSizeKb(): Long = rawStore.sizeKb()

    /** Rohdaten aus Arbeitsspeicher, Platte oder Netz — in dieser Reihenfolge. */
    /**
     * @param allowStale true = einen vorhandenen Cache unabhängig von Alter und Tag nehmen und
     *   NICHT ins Netz gehen. Für reine Neuauswertungen (Zyklenwechsel, Tageseintrag): alle
     *   Daten liegen lokal vor, und ohne Netz scheiterten diese Wege sonst an einem Abruf,
     *   den sie gar nicht brauchen. Der Snapshot trägt den Abrufzeitpunkt der Rohdaten, ein
     *   alter Stand bleibt also als solcher erkennbar.
     */
    private fun raw(cfg: AnalysisConfig, today: LocalDate, forceNetwork: Boolean,
                    maxAgeMs: Long = MAX_AGE_MS, allowStale: Boolean = false): RawBundle {
        if (isDemo) return memRaw?.takeIf { it.day == today.toString() }
            ?: DemoData.bundle(today, cfg.fetchDays).also { memRaw = it }
        if (!forceNetwork) {
            val candidate = memRaw ?: rawStore.load()?.also { memRaw = it }
            if (allowStale && candidate != null && candidate.fetchDays >= cfg.fetchDays &&
                candidate.schema == RawBundle.SCHEMA) return candidate
            /* Wiederverwenden nur, wenn die Daten vom selben Tag stammen, tief genug
               reichen UND nicht zu alt sind. Ohne Altersgrenze würde die App den ganzen
               Tag auf dem Morgenstand hängen bleiben, obwohl Garmin und Karoo laufend
               nachliefern. */
            val ageOk = candidate != null && System.currentTimeMillis() - candidate.savedAt < maxAgeMs
            if (candidate != null && ageOk && candidate.day == today.toString() &&
                candidate.fetchDays >= cfg.fetchDays && candidate.schema == RawBundle.SCHEMA) return candidate
        }
        /* Ausstehendes Befinden ZUERST senden: dann liefert der folgende Abruf schon den Stand des
           Servers mit dem Eintrag, und die Regel „Server hat das letzte Wort" greift sauber. */
        syncPendingSubjective()
        val fresh = icu.fetchRaw(cfg, today)
        /* Gehören die lokalen Daten zu einem anderen Athleten? Maßgeblich ist die Kennung aus
           dem Profil, nicht das Eingabefeld: mit „0" liefert der Schlüssel den Athleten. */
        fresh.athleteId?.let { id ->
            val known = meta.athleteId
            if (known != null && known != id) {
                AppLog.w("Anderer Athlet als bisher — Verlauf, Kraft-Cache und Tageseinträge verworfen")
                forgetAthleteData()
            }
            meta.athleteId = id
        }
        memRaw = fresh
        rawStore.save(fresh)
        // Zeitzone merken, damit „heute“ auch ohne Rohdaten-Cache stimmt; ohne Angabe bleibt die alte.
        fresh.timezone?.let { meta.athleteZone = it }
        return fresh
    }

    /**
     * @param streamBudget neue Stream-Abrufe für die Vergleichsfenster des Formaufbaus
     * @param allowNetwork false = ausschließlich aus dem Kraft-Cache rechnen
     */
    private fun evaluate(bundle: RawBundle, cfg: AnalysisConfig, today: LocalDate,
                         streamBudget: Int, allowNetwork: Boolean = true): Pair<Snapshot, ReadinessResult> {
        // Eigene Befindens-Einträge wirken sofort, auch bevor intervals.icu sie bestätigt hat
        val mapped = icu.map(bundle.copy(wellness = SubjectiveOverlay.apply(bundle.wellness, prefs.subjectiveByDay)), today)
        val enriched = if (isDemo) {
            val tq = DemoData.torque(bundle.activities, today)
            TorqueRepository.Result(mapped.sessions.map { s -> tq[s.id]?.let { s.copy(torque = it) } ?: s },
                TorqueScan(tq.size, 0, 0))
        } else torque.enrich(mapped.sessions, mapped.thresholds, cfg, today, streamBudget, allowNetwork)
        if (isDemo) backfillDemoHistory(mapped, enriched.sessions, cfg, today)
        val result = ReadinessEngine.evaluate(
            mapped.wellness, enriched.sessions, mapped.thresholds, cfg, today, enriched.scan, mapped.planned)

        /* Erholungsbasis festhalten (nur den Morgenwert) und gegen die eigene Verteilung
           einordnen. Der Basiswert statt des angezeigten Scores: der Belastungsabzug
           beschreibt den Trainingsplan, nicht den Erholungszustand. Abgelegt unter dem
           heutigen Datum — die neueste Wellness-Zeile kann noch die von gestern sein, und
           der gestrige Morgenwert würde dann überschrieben. */
        val dateKey = today.toString()
        /* Nur Rohdaten von heute dürfen den heutigen Morgenwert schreiben: eine Neuauswertung
           aus einem Cache von gestern legte sonst den gestrigen Stand unter dem heutigen
           Datum ab und verzerrte die Einordnung. */
        val m = result.metrics
        if (isDemo || ScoreHistory.morningRecordAllowed(bundle.day, dateKey,
                m.hrvAgeDays, m.rhrAgeDays, m.sleepAgeDays)) {
            scoreHistory.record(dateKey, result.baseScore,
                today.minusDays(180).toString(), overwrite = !result.loadHistory.trainedToday)
        }
        val ctx = scoreHistory.classify(result.baseScore, dateKey)?.let {
            "Erholungslage: ${it.label} · Perzentil ${it.percentile} deiner letzten ${it.days} Messtage (Basis-Median ${it.median})"
        }
        /* „Stand" ist der Zeitpunkt des ABRUFS, nicht der Auswertung: eine Neuauswertung aus
           dem Cache macht die Daten nicht frischer. */
        val snap = SnapshotMapper.map(result, cfg, ctx).let {
            if (isDemo || bundle.savedAt <= 0) it else it.copy(updatedAt = bundle.savedAt)
        }.copy(vo2max = vo2maxView(bundle, today))
        snapshots.save(snap)
        return snap to result
    }

    /**
     * Rad-VO2max für die Anzeige, aus gespeicherten Auswertungen und ohne Netz. Steht neben dem Score:
     * scheitert sie, fehlt nur die Kachel.
     */
    private fun vo2maxView(bundle: RawBundle, today: LocalDate): Snapshot.Vo2max? = AppLog.attempt("VO2max auswerten") {
        val r = if (isDemo) CyclingVo2max.result(DemoData.vo2maxRides(today), complete = true, open = 0) else vo2max.result(bundle)
        SnapshotMapper.vo2max(r, today)
    }.getOrNull()

    /** Demo: Score-Verlauf der letzten Wochen einmalig nachrechnen, damit die Einordnung sichtbar ist. */
    private fun backfillDemoHistory(mapped: IcuMapper.RawData, sessions: List<Session>, cfg: AnalysisConfig, today: LocalDate) {
        if (scoreHistory.load().size >= 14) return
        for (back in 40 downTo 1) {
            val day = today.minusDays(back.toLong()); val iso = day.toString()
            val r = ReadinessEngine.evaluate(mapped.wellness.filter { it.date <= iso },
                sessions.filter { it.localDate < iso }, mapped.thresholds, cfg, day)
            scoreHistory.record(iso, r.baseScore, today.minusDays(180).toString(), overwrite = true)
        }
    }

    /**
     * Vollständiger Durchlauf. Muss außerhalb des Hauptthreads laufen.
     *
     * @param forceNetwork false = Rohdaten wiederverwenden, wenn sie jünger als `maxAgeMs` sind
     */
    suspend fun refresh(streamBudget: Int? = null, today: LocalDate = athleteToday(),
                        forceNetwork: Boolean = true,
                        maxAgeMs: Long = MAX_AGE_MS): Pair<Snapshot, ReadinessResult> = mutex.withLock {
        val cfg = prefs.config()
        evaluate(raw(cfg, today, forceNetwork, maxAgeMs), cfg, today, streamBudget ?: cfg.streamBudget)
    }

    // ---------------------------------------------------------------- Befinden

    /** Eingetragenes Befinden eines Tages (lokal); null, wenn nichts in der App eingetragen wurde. */
    fun subjectiveFor(date: String): SubjectiveRecord? = prefs.subjectiveByDay[date]

    /** Gibt es für den Tag schon ein Befinden — in der App eingetragen oder direkt in intervals.icu? */
    fun hasSubjective(date: String = athleteToday().toString()): Boolean {
        if (prefs.subjectiveByDay[date]?.valid == true) return true
        val w = (memRaw ?: rawStore.load())?.wellness?.firstOrNull { it.id == date } ?: return false
        return listOf(w.fatigue, w.soreness, w.stress, w.mood, w.motivation).any { it != null }
    }

    /**
     * Befinden speichern und sofort an intervals.icu senden. Scheitert das Senden (kein Netz),
     * bleibt der Eintrag lokal gültig und geht beim nächsten Abruf raus.
     * @return true, wenn intervals.icu den Eintrag bestätigt hat
     */
    suspend fun saveSubjective(date: String, r: SubjectiveRecord): Boolean = mutex.withLock {
        prefs.setSubjective(date, r.copy(savedAt = System.currentTimeMillis(), synced = false),
            LocalDate.parse(date).minusDays(SUBJECTIVE_KEEP_DAYS).toString())
        !isDemo && pushSubjective(date)
    }

    /** Unter dem Mutex aufrufen. */
    private fun pushSubjective(date: String): Boolean {
        val r = prefs.subjectiveByDay[date] ?: return true
        if (r.synced) return true
        val ok = AppLog.attempt("Befinden an intervals.icu senden") { client.putWellness(date, r.fields()) }.isSuccess
        if (ok) prefs.markSubjectiveSynced(date)
        return ok
    }

    /** Unter dem Mutex aufrufen. Höchstens die letzten Einträge, damit ein Rückstau den Abruf nicht blockiert. */
    private fun syncPendingSubjective() {
        if (isDemo || prefs.apiKey.isBlank()) return
        prefs.subjectiveByDay.filterValues { !it.synced && it.valid }.keys.sortedDescending().take(14)
            .forEach { pushSubjective(it) }
    }

    /** Nur neu auswerten — ohne Netz, für den Wechsel des Vergleichszeitraums. */
    suspend fun reevaluate(today: LocalDate = athleteToday()): Pair<Snapshot, ReadinessResult> = mutex.withLock {
        val cfg = prefs.config()
        evaluate(raw(cfg, today, forceNetwork = false, allowStale = true), cfg, today, streamBudget = 0, allowNetwork = false)
    }

    /**
     * Schlanker Lauf für das Widget. Rohdaten werden wiederverwendet, solange sie jünger als
     * [MAX_AGE_MS] sind — hat die App eben erst geladen, kommt der Lauf ohne Netzabruf aus.
     * Sonst höchstens die Wellness-, Aktivitäts- und Einstellungsabrufe (wenige Anfragen), dazu
     * der Stream einer neuen Einheit von heute oder gestern. Kein Nachladen der Vergleichsfenster.
     */
    suspend fun refreshLight(today: LocalDate = athleteToday()): Snapshot = mutex.withLock {
        val cfg = prefs.config()
        evaluate(raw(cfg, today, forceNetwork = false), cfg, today, streamBudget = 0).first
    }

    /**
     * Zugangsdaten speichern. Zwei Fälle, bewusst getrennt:
     *  – NUR DER SCHLÜSSEL ändert sich (neu erzeugt, nach Keystore-Verlust neu eingetragen): der
     *    Athlet ist derselbe. Verworfen werden nur die Rohdaten, damit sofort mit dem neuen
     *    Schlüssel abgerufen wird. Verlauf, Kraft-Cache (bis zu 240 Abrufe im Neuaufbau) und
     *    Tageseinträge bleiben.
     *  – EIN ANDERER ATHLET wird eingetragen: alles verwerfen, sonst rechnet die App mit
     *    fremden Rohdaten und mischt Perzentile zweier Konten.
     * Der Fall „Athlet 0, Schlüssel eines anderen Kontos" ist hier nicht erkennbar; ihn fängt
     * [raw] über die Kennung aus dem Athletenprofil ab.
     *
     * @return true, wenn die Daten eines anderen Athleten verworfen wurden
     */
    suspend fun saveAccount(apiKey: String, athlete: String): Boolean = mutex.withLock {
        val newKey = apiKey.trim()
        val newAthlete = athlete.ifBlank { "0" }
        val keyChanged = prefs.apiKey != newKey
        val otherAthlete = accountIsOtherAthlete(prefs.athlete, newAthlete, meta.athleteId)
        val changed = keyChanged || prefs.athlete != newAthlete
        prefs.apiKey = newKey
        prefs.athlete = newAthlete
        if (otherAthlete) {
            forgetAthleteData()
            snapshots.clear()
            meta.athleteZone = null
            meta.athleteId = null
        }
        if (changed) { memRaw = null; rawStore.clear(); vo2max.resume() }
        otherAthlete
    }

    /** Alles, was an einem Athleten hängt und nicht aus dem nächsten Abruf neu entsteht. Unter dem Mutex aufrufen. */
    private fun forgetAthleteData() {
        torqueStore.clear()
        vo2max.reset()
        scoreHistory.clear()
        prefs.clearNapsAndConfounders()
    }

    /**
     * Ein Schritt des Kraftdaten-Nachladens OHNE Auswertung: nur Streams holen und in den Cache
     * schreiben. Zurück kommt die Zahl der noch offenen Einheiten. Die Auswertung macht
     * [evaluateCurrent] — einmal am Ende, und in der App zwischendurch selten.
     */
    suspend fun torqueBatch(today: LocalDate = athleteToday()): Int = mutex.withLock {
        /* Demo: die Einheiten sind erfunden und tragen ihre Kraftdaten schon in sich. Ein Abruf
           ginge mit Demo-Kennungen an intervals.icu (am Gerät gesehen: HTTP 401 je Einheit). */
        if (isDemo) return@withLock 0
        val cfg = prefs.config()
        val bundle = raw(cfg, today, forceNetwork = false)
        val mapped = icu.map(bundle, today)
        val enriched = torque.enrich(mapped.sessions, mapped.thresholds, cfg, today, budget = 6, allowNetwork = true)
        enriched.scan.missing
    }

    /**
     * Ein Schritt der VO2max-Auswertung: neue Radfahrten holen und je Fahrt einmal auswerten, OHNE
     * den Snapshot anzufassen — das macht [evaluateCurrent].
     */
    suspend fun vo2maxBatch(today: LocalDate = athleteToday()): Vo2maxRepository.Step = mutex.withLock {
        if (isDemo || prefs.apiKey.isBlank()) return@withLock Vo2maxRepository.Step(0, false)
        vo2max.step(raw(prefs.config(), today, forceNetwork = false), today, budget = 6)
    }

    /** Auswertung aus Rohdaten und Kraft-Cache, ohne neue Streams. Für Zwischenstände und den Abschluss. */
    suspend fun evaluateCurrent(today: LocalDate = athleteToday()): Snapshot = mutex.withLock {
        val cfg = prefs.config()
        evaluate(raw(cfg, today, forceNetwork = false), cfg, today, streamBudget = 0).first
    }
}

/**
 * Trägt der Nutzer einen ANDEREN Athleten ein? Nur dann, wenn eine ausdrückliche Kennung
 * eingetragen wird, die weder dem bisherigen Feld noch der zuletzt gesehenen Profil-Kennung
 * entspricht. „0" heißt „der Athlet des Schlüssels" und sagt für sich nichts aus; der Wechsel
 * von „0" auf die eigene Kennung ist derselbe Athlet.
 */
internal fun accountIsOtherAthlete(oldField: String, newField: String, knownId: String?): Boolean =
    newField != "0" && newField != oldField && !newField.equals(knownId, ignoreCase = true)

/** Genau eine Repository-Instanz je Prozess — geteilt von App, Workern und Widget. */
object RepoProvider {
    @Volatile private var instance: ReadinessRepository? = null

    fun get(context: Context): ReadinessRepository =
        instance ?: synchronized(this) {
            instance ?: ReadinessRepository(context.applicationContext).also { instance = it }
        }
}
