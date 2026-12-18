package com.readiness.app.ui

import com.readiness.app.data.IcuException
import java.io.IOException
import java.util.Locale

/** Eingabeprüfung für die Einstellungen. Liefert `null`, wenn der Wert gültig ist. */
object InputCheck {
    private val ATHLETE = Regex("[0-9a-zA-Z]+")

    /**
     * Schlafbedarf für das Eingabefeld: deutsches Komma, ohne überflüssige Nullen (7,5 statt 7,50).
     * Die Locale ist fest, damit das Gerät mit anderer Systemsprache denselben Text zeigt. Die
     * Rückrichtung (`replace(',', '.')` beim Speichern) passt dazu.
     */
    fun sleepNeedText(hours: Double?): String =
        hours?.let { String.format(Locale.GERMANY, "%.2f", it).trimEnd('0').trimEnd('.', ',') } ?: ""

    /** Athleten-ID: leer (= „0“) oder nur Buchstaben und Ziffern, z. B. „i12345“. */
    fun athleteError(raw: String): String? {
        val v = raw.trim()
        return if (v.isEmpty() || ATHLETE.matches(v)) null
        else "Nur Buchstaben und Ziffern erlaubt, z. B. i12345."
    }

    /** Schlafbedarf: leer (= aus der Historie) oder eine Zahl von 4 bis 12 Stunden, „,“ oder „.“. */
    fun sleepError(raw: String): String? {
        val v = raw.trim()
        if (v.isEmpty()) return null
        val h = v.replace(',', '.').toDoubleOrNull()
        return if (h != null && h.isFinite() && h in 4.0..12.0) null
        else "Zwischen 4 und 12 Stunden angeben, z. B. 8 oder 7,5."
    }
}

/**
 * Verständlicher Text für einen Fehler beim Laden. Die Rohmeldung des Clients
 * („HTTP 401 bei /athlete/…“) bleibt in den Logs, nicht im Bildschirm.
 *
 * @param stand Beschreibung des angezeigten Standes („heute, 05:31 Uhr“) oder null ohne Stand
 */
fun loadErrorText(e: Throwable, stand: String?): String = when {
    e is IcuException && (e.code == 401 || e.code == 403) ->
        "API-Key oder Athleten-ID prüfen (intervals.icu meldet HTTP ${e.code})."
    e is IcuException && e.code == 429 ->
        "intervals.icu drosselt gerade, später erneut versuchen."
    e is IcuException ->
        "intervals.icu antwortet gerade nicht (HTTP ${e.code}), später erneut versuchen."
    e is IOException ->
        if (stand != null) "Keine Verbindung — gezeigt wird der Stand von $stand."
        else "Keine Verbindung und noch kein gespeicherter Stand."
    else -> "Der Stand konnte nicht aktualisiert werden. Bitte später erneut versuchen."
}
