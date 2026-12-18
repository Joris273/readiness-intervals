package com.readiness.app.repo

import com.readiness.app.data.AppLog
import com.readiness.app.data.IcuClient
import com.readiness.app.data.MetaStore
import com.readiness.app.data.RawBundle
import com.readiness.app.domain.AnalysisConfig
import java.time.LocalDate

/**
 * Beschafft Rohdaten und übersetzt sie in Domänenmodelle. Rechnet selbst nichts aus,
 * was zur Auswertung gehört — diese Trennung ersetzt die Ladefunktion des Prototyps,
 * die Abruf, Berechnung und Darstellung in einer einzigen Prozedur vermischt hatte.
 */
class IcuRepository(private val client: IcuClient, private val meta: MetaStore) {

    /**
     * Rohantwort holen — in der Form, in der sie sich unverändert speichern lässt.
     *
     * [today] ist der Kalendertag des ATHLETEN (siehe `AthleteClock`), nicht des Telefons.
     */
    fun fetchRaw(cfg: AnalysisConfig, today: LocalDate): RawBundle {
        val newest = today.toString()
        // Immer die volle Tiefe holen, damit ein Zyklenwechsel ohne Netzabruf auskommt
        val oldest = today.minusDays(cfg.fetchDays.toLong()).toString()

        /* Athletenprofil: Zeitzone und Name. Scheitert nur das Profil, bleibt die zuletzt
           gemerkte Zone gültig — die Einheiten selbst werden davon nicht berührt. */
        val profile = AppLog.attempt("Athletenprofil abrufen") { client.profile() }.getOrNull()

        val wellness = client.wellness(oldest, newest).sortedBy { it.id }
        var activities = client.activities(oldest, newest)
        val settings = client.sportSettings()
        /* Kalender: geplante Einheiten von heute und morgen. Fehlt er (Fehler, kein Plan), gibt es
           einfach keinen Planhinweis — die Bewertung hängt nicht davon ab. */
        val events = AppLog.attempt("Kalender abrufen") {
            client.events(newest, today.plusDays(1).toString())
        }.getOrDefault(emptyList())

        /* Selbstheilung: fehlen Leistungs- oder HF-Feld vollständig, heißen sie
           vermutlich anders als erwartet. Dann einmalig eine kleine Stichprobe OHNE
           Feldfilter holen und die Namen am echten Objekt ermitteln. Der Regelfall
           bleibt der schlanke, gefilterte Abruf. Höchstens EINMAL je Tag: fehlen die
           Werte dauerhaft (z. B. kein Leistungsmesser), wäre sonst jeder Abruf um eine
           zusätzliche Anfrage größer. */
        if (activities.none { it.normalizedPower != null } || activities.none { it.heartRate != null }) {
            if (meta.fieldSampleDay != newest) {
                meta.fieldSampleDay = newest
                AppLog.attempt("Feldnamen-Stichprobe") {
                    val sample = client.activities(today.minusDays(30).toString(), newest, fields = null)
                    val byId = sample.associateBy { it.id }
                    activities = activities.map { a -> byId[a.id] ?: a }
                }
            }
        }

        return RawBundle(
            day = newest, savedAt = System.currentTimeMillis(), fetchDays = cfg.fetchDays,
            wellness = wellness, activities = activities, sportSettings = settings,
            athleteName = profile?.name, athleteId = profile?.id?.takeIf { it.isNotBlank() }, timezone = profile?.timezone?.takeIf { it.isNotBlank() },
            events = events, schema = RawBundle.SCHEMA,
        )
    }

    /** Rohantwort in Domänenmodelle übersetzen. Rein rechnend, ohne Netzzugriff. */
    fun map(b: RawBundle, today: LocalDate): IcuMapper.RawData = IcuMapper.map(b, today)
}
