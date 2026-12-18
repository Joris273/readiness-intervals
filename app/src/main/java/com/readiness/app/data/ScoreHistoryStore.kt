package com.readiness.app.data

import android.content.Context
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Verlauf der Tageswerte, um den Score einordnen zu können.
 *
 * Das Problem, das damit gelöst wird: Alle Teilscores messen gegen die EIGENE Baseline.
 * Wer stabil und gut erholt ist, liegt deshalb fast immer im oberen Bereich — der Wert
 * wirkt dann pauschal hoch, obwohl er korrekt ist. Statt die Skala künstlich zu spreizen,
 * wird der Wert gegen die eigene Verteilung eingeordnet.
 *
 * Gespeichert wird der BASISWERT (Erholungszustand ohne Belastungsabzug) und nur der
 * Morgenwert je Tag. Die frühere Datei `scores.json` enthielt angezeigte Werte mit Abzug
 * und wurde nach dem Training überschrieben; sie wird deshalb nicht weitergeführt.
 */
class ScoreHistoryStore(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "scores_base.json"))

    private val bad = File(file.parentFile, file.name + ".bad")
    private val ser = MapSerializer(String.serializer(), Int.serializer())

    private sealed class Read {
        /** Datei fehlt oder ist leer: echter Anfangszustand. */
        object Missing : Read()
        class Loaded(val map: Map<String, Int>) : Read()
        /** Unlesbar. `backedUp` = die Kopie als `.bad` ist gelungen, erst dann darf die Quelle ersetzt werden. */
        class Broken(val backedUp: Boolean) : Read()
    }

    private fun read(): Read {
        if (!file.exists()) return Read.Missing
        return try {
            val text = file.readText()
            if (text.isBlank()) Read.Missing else Read.Loaded(AppJson.decodeFromString(ser, text))
        } catch (e: Exception) {
            AppLog.w("Score-Verlauf unlesbar — gesichert als ${bad.name}", e)
            Read.Broken(runCatching { file.copyTo(bad, overwrite = true) }.isSuccess)
        }
    }

    fun load(): Map<String, Int> = when (val r = read()) {
        is Read.Loaded -> r.map
        else -> emptyMap()
    }

    /**
     * @param overwrite false nach einer heutigen Einheit: ein vorhandener Morgenwert bleibt stehen
     *
     * Lesefehler: die defekte Datei wird als `.bad` gesichert, bevor neue Einträge sie ersetzen.
     * Gelingt auch die Sicherung nicht, wird NICHTS geschrieben — die Quelle bleibt unangetastet.
     */
    fun record(date: String, score: Int?, keepFrom: String, overwrite: Boolean) {
        val r = read()
        if (r is Read.Broken && !r.backedUp) return
        val before = (r as? Read.Loaded)?.map ?: emptyMap()
        val after = ScoreHistory.merge(before, date, score, keepFrom, overwrite)
        if (after == before && r !is Read.Broken) return
        AppLog.attempt("Score-Verlauf speichern") { AtomicWrite.write(file, AppJson.encodeToString(ser, after)) }
    }

    fun classify(score: Int?, today: String, window: Int = 60): ScoreHistory.Context? =
        ScoreHistory.classify(load(), score, today, window)

    /** Kontowechsel: Verlauf des alten Kontos verwerfen. */
    fun clear() {
        runCatching { file.delete() }
        runCatching { bad.delete() }
    }
}

/** Reine Logik des Score-Verlaufs — ohne Dateizugriff testbar. */
object ScoreHistory {

    data class Context(val percentile: Int, val median: Int, val days: Int, val label: String)

    /**
     * Darf die Auswertung den Morgenwert unter dem heutigen Datum festschreiben? Nur wenn die
     * Rohdaten von heute stammen UND mindestens eine Messung von heute vorliegt (HRV, Ruhepuls
     * oder Schlaf mit Alter 0). Sonst würde ein Wert aus gestrigen Messungen als heutiger
     * Morgenwert eingefroren, sobald heute schon trainiert wurde.
     */
    fun morningRecordAllowed(bundleDay: String, dateKey: String,
                             hrvAgeDays: Int?, rhrAgeDays: Int?, sleepAgeDays: Int?): Boolean =
        bundleDay == dateKey && listOf(hrvAgeDays, rhrAgeDays, sleepAgeDays).any { it == 0 }

    fun merge(all: Map<String, Int>, date: String, score: Int?, keepFrom: String, overwrite: Boolean): Map<String, Int> {
        if (score == null || date.isBlank()) return all
        if (!overwrite && all.containsKey(date)) return all
        return (all + (date to score)).filterKeys { it >= keepFrom }
    }

    /** Einordnung des heutigen Werts in die eigene Verteilung der letzten `window` Tage. */
    fun classify(all: Map<String, Int>, score: Int?, today: String, window: Int = 60): Context? {
        if (score == null) return null
        val from = runCatching { LocalDate.parse(today).minusDays(window.toLong()).toString() }.getOrNull() ?: return null
        val hist = all.filterKeys { it != today && it >= from && it < today }.values.toList()
        if (hist.size < 14) return null      // zu wenig Verlauf für eine Einordnung
        /* Mittelrang: Gleichstände zählen zur Hälfte. Der Score sättigt bei 100, Gleichstände
           sind also die Regel — mit „nur echt kleiner" bekam der bestmögliche Wert das
           Etikett „unterdurchschnittlich", sobald die Mehrzahl der Tage ebenfalls bei 100 lag. */
        val below = hist.count { it < score }
        val equal = hist.count { it == score }
        val pct = ((below + equal / 2.0) * 100.0 / hist.size).roundToInt()
        val median = hist.sorted().let {
            if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2
        }
        val label = when {
            pct >= 80 -> "einer deiner besten Tage"
            pct >= 60 -> "überdurchschnittlich für dich"
            pct >= 40 -> "ein durchschnittlicher Tag"
            pct >= 20 -> "unterdurchschnittlich für dich"
            else -> "einer deiner schwächsten Tage"
        }
        return Context(pct, median, hist.size, label)
    }
}
