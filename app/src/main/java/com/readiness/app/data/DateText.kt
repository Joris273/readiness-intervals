package com.readiness.app.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/*
 * Einheitliche Datumsdarstellung für Oberfläche, Widgets und Berichtstexte.
 *
 * Intern rechnet die App mit ISO-Daten („2026-12-09“). Angezeigt wird ausschließlich
 * „TT.MM.“ (Diagrammachsen, kurze Platzangaben) bzw. „TT.MM.JJJJ“ (Titel, Hinweise).
 */

/** ISO-Datum („yyyy-MM-dd“) als „TT.MM.“; unlesbare Eingaben bleiben unverändert. */
fun dayShort(iso: String?): String =
    parseIso(iso)?.let { String.format(Locale.ROOT, "%02d.%02d.", it.dayOfMonth, it.monthValue) } ?: iso.orEmpty()

/** ISO-Datum als „TT.MM.JJJJ“; unlesbare Eingaben bleiben unverändert. */
fun dayFull(iso: String?): String =
    parseIso(iso)?.let { String.format(Locale.ROOT, "%02d.%02d.%04d", it.dayOfMonth, it.monthValue, it.year) } ?: iso.orEmpty()

internal fun parseIso(iso: String?): LocalDate? = iso?.let { runCatching { LocalDate.parse(it.trim()) }.getOrNull() }

/** Kalendertag (lokale Zeitzone) eines Zeitstempels. */
fun localDayOf(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
    Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()

/** Stand ist von heute. Ein Zeitstempel 0 (nie berechnet) gilt als nicht aktuell. */
fun isCurrentDay(epochMs: Long, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Boolean =
    epochMs > 0 && localDayOf(epochMs, zone) == today

/** Uhrzeit „HH:mm“ eines Zeitstempels. */
fun clockOf(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val t = Instant.ofEpochMilli(epochMs).atZone(zone)
    return String.format(Locale.ROOT, "%02d:%02d", t.hour, t.minute)
}

/**
 * Lange Form für Hinweise: „heute, 05:31 Uhr“, „gestern, 21:14 Uhr“ oder „08.12.2026, 21:14 Uhr“.
 * Ohne gültigen Zeitstempel: „unbekannt“.
 */
fun standPhrase(epochMs: Long, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
    if (epochMs <= 0) return "unbekannt"
    val day = localDayOf(epochMs, zone)
    val label = when (day) {
        today -> "heute"
        today.minusDays(1) -> "gestern"
        else -> String.format(Locale.ROOT, "%02d.%02d.%04d", day.dayOfMonth, day.monthValue, day.year)
    }
    return "$label, ${clockOf(epochMs, zone)} Uhr"
}

/** Knappe Form für enge Platzverhältnisse (Widget): „gestern“ oder „TT.MM.“. */
fun standShort(epochMs: Long, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
    if (epochMs <= 0) return "unbekannt"
    val day = localDayOf(epochMs, zone)
    return when (day) {
        today.minusDays(1) -> "gestern"
        else -> String.format(Locale.ROOT, "%02d.%02d.", day.dayOfMonth, day.monthValue)
    }
}
