package com.readiness.app.data

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Die EINE Stelle, an der „heute“ bestimmt wird.
 *
 * intervals.icu datiert Einheiten und Wellness-Tage in der Zeitzone des Athleten. Das Telefon
 * kann auf Reisen anders liegen: `LocalDate.now()` ergäbe dann um Mitternacht ±1 Tag Versatz
 * gegenüber den Daten. Deshalb liest die App die Zone aus dem Athletenprofil und rechnet alle
 * Tagesgrenzen (Abrufgrenzen, Cache-Tag, Morgenwert, Anzeige „heute/gestern“) damit.
 *
 * Ausnahme: die Uhrzeit-Planung des Morgenlaufs (06:30) bleibt in Systemzeit (WorkManager arbeitet damit).
 */
object AthleteClock {

    /** Zone aus einem IANA-Namen. Leer oder ungültig → [fallback] (Systemzone). */
    fun zoneOf(name: String?, fallback: ZoneId = ZoneId.systemDefault()): ZoneId =
        name?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { ZoneId.of(it) }.getOrNull() }
            ?: fallback

    /** Kalendertag in [zone] zum Zeitpunkt [nowMs]. */
    fun today(zone: ZoneId, nowMs: Long = System.currentTimeMillis()): LocalDate =
        Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()

    /** „Heute“ für die gemerkte Athletenzone. */
    fun todayFor(zoneName: String?, nowMs: Long = System.currentTimeMillis()): LocalDate =
        today(zoneOf(zoneName), nowMs)

    /** „Heute“ aus den gemerkten Athletendaten, für Aufrufer mit Context (ViewModel). */
    fun today(context: Context): LocalDate = todayFor(MetaStore(context).athleteZone)
}
