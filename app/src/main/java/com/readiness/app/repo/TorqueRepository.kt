package com.readiness.app.repo

import com.readiness.app.data.AppLog
import com.readiness.app.data.IcuClient
import com.readiness.app.data.IcuException
import com.readiness.app.data.TorqueEntry
import com.readiness.app.data.TorqueStore
import com.readiness.app.domain.AnalysisConfig
import com.readiness.app.domain.Session
import com.readiness.app.domain.Streams
import com.readiness.app.domain.Thresholds
import com.readiness.app.domain.TorqueScan
import com.readiness.app.domain.Zones
import java.time.LocalDate
import kotlin.math.abs

/**
 * Kraftkennwerte aus den Roh-Streams, inkrementell und zwischengespeichert.
 *
 * Streams haben keinen Sammel-Endpunkt: eine Anfrage je Einheit. Beim ersten Aufbau
 * wird deshalb nur ein Kontingent geholt, damit sofort etwas angezeigt werden kann; den
 * Rest holt ein Hintergrundlauf nach. Das Budget wird HÄLFTIG auf aktuelles und älteres
 * Vergleichsfenster verteilt — sonst verbrauchen die neueren Einheiten alles und der
 * ältere Zeitraum bleibt über viele Durchläufe leer, was in der Anzeige wie „keine
 * Daten" aussieht, obwohl sie nur noch nicht geholt sind.
 *
 * EIN ABRUF JE EINHEIT, FÜR ALLES. Aus demselben Stream entstehen die Kraftkennwerte und
 * die Sekunden Drehmomentarbeit (≥85 % FTP bei ≤70 rpm), und beides liegt danach im Cache.
 * Früher holte ein zweiter Weg die Drehmomentarbeit für heute und gestern bei jedem
 * Durchlauf neu aus dem Netz — und lieferte in den Läufen ohne Stream-Budget (Widget,
 * Zyklenwechsel, Tageseintrag) gar nichts. Derselbe Tag wurde dadurch je nach Codepfad mit
 * oder ohne harten Reiz bewertet, und App und Widget zeigten verschiedene Scores.
 */
class TorqueRepository(
    /** Roh-Streams einer Einheit; wirft bei Fehlschlag. Als Funktion, damit der Cache ohne Netz prüfbar ist. */
    private val streams: (activityId: String) -> Map<String, List<Double?>>,
    private val store: TorqueStore,
) {
    constructor(client: IcuClient, store: TorqueStore) : this({ id -> client.streams(id) }, store)

    data class Result(val sessions: List<Session>, val scan: TorqueScan)

    /** In diesem Prozess gescheiterte Abrufe — sie stellen sich hinten an, statt das Budget zu blockieren. */
    private val failed = HashSet<String>()

    /**
     * Zeitpunkt des letzten Fehlversuchs je Einheit. Die Einheiten von heute und gestern werden
     * außerhalb des Budgets geholt; scheitert eine dauerhaft, fragte sie sonst jeder Schritt
     * des Nachladens erneut an — bis zu 41 gleiche Fehlabrufe in Folge.
     */
    private val failedAt = HashMap<String, Long>()

    /**
     * @param budget neue Stream-Abrufe für die Vergleichsfenster
     * @param allowNetwork false = reine Neuauswertung aus dem Cache
     */
    fun enrich(sessions: List<Session>, thresholds: Thresholds, cfg: AnalysisConfig,
               today: LocalDate = LocalDate.now(), budget: Int = cfg.streamBudget,
               allowNetwork: Boolean = true): Result {
        val cache = store.load()
        var dirty = false
        val cutoff = today.minusDays((2L * cfg.windowDays)).toString()
        val mid = today.minusDays(cfg.windowDays.toLong()).toString()

        val candidates = sessions.filter {
            it.type in Zones.CYCLING && it.id.isNotEmpty() && it.localDate >= cutoff && it.movingTimeSec >= 300
        }

        fun ftpOf(s: Session): Int? =
            if (s.trainer) thresholds.indoorFtp ?: thresholds.outdoorFtp else thresholds.outdoorFtp ?: thresholds.indoorFtp

        /* Drehmomentarbeit fehlt oder wurde gegen eine inzwischen geänderte FTP gezählt. Nur
           für die Tage relevant, auf die die Belastungshistorie zurückschaut. */
        val loadFrom = today.minusDays(LOAD_HISTORY_DAYS).toString()
        fun needsWork(s: Session): Boolean {
            if (s.localDate < loadFrom) return false
            val e = cache[s.id] ?: return true
            val ftp = ftpOf(s) ?: return false
            return e.tw == null || e.twFtp == null || abs(e.twFtp - ftp) > FTP_TOLERANCE * ftp
        }

        if (allowNetwork) {
            val urgentFrom = today.minusDays(1).toString()
            val open = candidates.filter { cache[it.id] == null || needsWork(it) }
            /* Heute und gestern tragen die Tagesempfehlung und werden deshalb immer geholt,
               auch im schlanken Lauf — eine Anfrage je neuer Einheit, danach nie wieder. */
            val nowMs = System.currentTimeMillis()
            val urgent = open.filter { it.localDate >= urgentFrom && nowMs - (failedAt[it.id] ?: 0L) >= URGENT_RETRY_MS }
            val rest = (open - urgent.toSet()).sortedBy { it.id in failed }   // stabil: Gescheiterte ans Ende
            val recalc = rest.filter { cache[it.id] != null }
            val missing = rest.filter { cache[it.id] == null }
            val older = missing.filter { it.localDate < mid }
            val recent = missing.filter { it.localDate >= mid }
            val left = (budget - recalc.size).coerceAtLeast(0)
            val half = (left + 1) / 2
            val pending = urgent +
                (recalc + older.take(half) + recent.take(left - minOf(half, older.size))).take(budget.coerceAtLeast(0))

            /* FEHLSCHLAG IST KEIN ERGEBNIS. Ein gescheiterter Abruf hinterlässt keinen Eintrag —
               sonst wäre er von „geladen, aber ohne qualifizierendes Fenster" nicht zu
               unterscheiden und würde nie wieder angefasst; ein einzelner Netzfehler löschte
               damit dauerhaft die Kraftdaten einer Einheit. Nur das echte Leerergebnis wird
               gespeichert. */
            var throttled = false
            pending.forEach { s ->
                /* Drosselt der Server, ist jede weitere Anfrage dieses Laufs zwecklos und
                   verlängert die Sperre nur. Die übrigen Einheiten bleiben offen. */
                if (throttled) return@forEach
                val res = AppLog.attempt("Streams ${s.id} abrufen") { streams(s.id) }
                val st = res.getOrNull()
                if (st == null) {
                    failed += s.id; failedAt[s.id] = System.currentTimeMillis()
                    if ((res.exceptionOrNull() as? IcuException)?.throttled == true) throttled = true
                    return@forEach
                }
                failed -= s.id; failedAt -= s.id
                val norm = Streams.normalize(st["watts"], st["cadence"], st["heartrate"], st["time"])
                val ftp = ftpOf(s)
                cache[s.id] = (if (norm == null) TorqueEntry() else TorqueEntry.from(Streams.metrics(norm))).copy(
                    tw = if (norm == null) 0 else ftp?.let { Streams.torqueWorkSeconds(norm, it.toDouble()) },
                    twFtp = ftp)
                dirty = true
            }
        }

        /* Cache NICHT auf das aktuelle Fenster begrenzen, sondern auf das größtmögliche.
           Sonst wirft ein Wechsel auf einen kürzeren Vergleichszeitraum die Daten des
           längeren weg — und beim Zurückschalten müsste alles erneut geladen werden. */
        val keepFrom = today.minusDays(2L * AnalysisConfig.CYCLE_DAYS * 3).toString()
        val keep = sessions.filter {
            it.type in Zones.CYCLING && it.id.isNotEmpty() && it.localDate >= keepFrom
        }.map { it.id }.toSet()
        if (cache.keys.retainAll(keep)) dirty = true
        if (dirty) store.save(cache)

        val enriched = sessions.map { s ->
            cache[s.id]?.let { s.copy(torque = it.toDomain(), torqueWorkSec = it.tw ?: 0) } ?: s
        }
        val openNew = candidates.count { cache[it.id] == null && it.localDate >= mid }
        val openOld = candidates.count { cache[it.id] == null && it.localDate < mid }
        return Result(enriched, TorqueScan(candidates.size, openNew + openOld, openOld))
    }

    private companion object {
        /** So weit zählt die Belastungshistorie Qualitätstage zurück. */
        const val LOAD_HISTORY_DAYS = 10L
        /** Erst eine FTP-Änderung über diesem Anteil verschiebt die 85-%-Schwelle spürbar. */
        const val FTP_TOLERANCE = 0.02
        /** Frühestens nach dieser Zeit wird ein gescheiterter Abruf von heute/gestern wiederholt. */
        const val URGENT_RETRY_MS = 10 * 60 * 1000L
    }
}
