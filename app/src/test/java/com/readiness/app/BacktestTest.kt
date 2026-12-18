package com.readiness.app

import com.readiness.app.data.ActivityDto
import com.readiness.app.data.AppJson
import com.readiness.app.data.WellnessDto
import com.readiness.app.domain.*
import com.readiness.app.repo.IcuMapper
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import kotlin.math.exp

/**
 * Backtest auf ECHTEN Rohdaten: die MORGENANSICHT Tag für Tag über die letzten 90 Tage, jeweils
 * nur mit dem, was am Morgen dieses Tages bekannt war.
 *
 * Kein Tagesleck: Einheiten zählen nur mit Datum VOR dem Auswertungstag. Die heutige Wellness-Zeile
 * trägt die CTL/ATL des Vortags, abgeklungen um einen Tag (kc = 1 − e^(−1/42), ka = 1 − e^(−1/7)),
 * und keine Last. Die Messwerte (HRV, Ruhepuls, Schlaf, Befinden) bleiben die des Morgens.
 *
 * Datenquelle: Umgebungsvariable `READINESS_RAW` mit dem Pfad zu einer JSON-Datei, die `wellness`
 * und `activities` im intervals.icu-Format enthält — der Rohdaten-Cache der App oder die Ausgabe
 * von `tools/fetch-backtest-data.ps1`. Die Datei bleibt außerhalb des Repos. Ohne die Variable
 * wird der Test übersprungen (`Assume`).
 */
class BacktestTest {

    private val kc = 1 - exp(-1.0 / 42)
    private val ka = 1 - exp(-1.0 / 7)

    /** Morgenbewertung eines Tages. `sessionsUntilToday` = true zählt auch die Einheiten von heute mit (Gegenlauf). */
    private fun morning(data: IcuMapper.RawData, day: LocalDate, sessionsUntilToday: Boolean): ReadinessResult? {
        val iso = day.toString()
        val actual = data.wellness.firstOrNull { it.date == iso }
        val prev = data.wellness.lastOrNull { it.date < iso && it.ctl != null && it.atl != null }
        if (prev == null && actual == null) return null
        val history = data.wellness.filter { it.date < iso }
        val today = (actual ?: WellnessDay(iso)).copy(
            date = iso,
            ctl = prev?.ctl?.times(1 - kc),
            atl = prev?.atl?.times(1 - ka),
            load = 0.0,
        )
        val wl = history + today
        val ss = data.sessions.filter { if (sessionsUntilToday) it.localDate <= iso else it.localDate < iso }
        return ReadinessEngine.evaluate(wl, ss, data.thresholds, AnalysisConfig(), day)
    }

    @Test fun letzteNeunzigTage() {
        val path = System.getenv("READINESS_RAW")
        assumeTrue("READINESS_RAW nicht gesetzt — Backtest übersprungen", !path.isNullOrBlank() && File(path).exists())
        val root = AppJson.parseToJsonElement(File(path!!).readText()).jsonObject
        val wellness = AppJson.decodeFromJsonElement(ListSerializer(WellnessDto.serializer()), root["wellness"] as? JsonArray ?: JsonArray(emptyList()))
        val activities = AppJson.decodeFromJsonElement(ListSerializer(ActivityDto.serializer()), root["activities"] as? JsonArray ?: JsonArray(emptyList()))
        val lastDay = wellness.maxOfOrNull { it.id }?.let { LocalDate.parse(it) } ?: return
        val data = IcuMapper.map(wellness, activities, today = lastDay)
        val firstWellness = data.wellness.minOfOrNull { it.date }

        val verdicts = HashMap<Verdict, Int>()
        val notes = HashMap<String, Int>()
        var forced = 0; var suppressed = 0; var evaluated = 0; var skipped = 0; var skippedWithData = 0
        var mismatches = 0
        println("Datum       Ampel    Basis  Gründe")
        for (back in 89 downTo 0) {
            val day = lastDay.minusDays(back.toLong())
            val r = morning(data, day, sessionsUntilToday = false)
            if (r == null) {
                skipped++
                if (firstWellness != null && firstWellness <= day.toString()) skippedWithData++
                continue
            }
            evaluated++
            val v = r.recommendation.morning
            verdicts[v] = (verdicts[v] ?: 0) + 1
            if (r.loadHistory.forceRest) forced++
            if (r.metrics.hrvSuppressed) suppressed++
            val why = r.recommendation.notes.map { n -> n.code.name + (n.limit?.let { ":" + it.code.name } ?: "") }
            why.forEach { notes[it] = (notes[it] ?: 0) + 1 }
            println("${day}  ${v.name.padEnd(7)}  ${(r.baseScore?.toString() ?: "–").padStart(5)}  ${why.joinToString(", ")}")

            // Gegenlauf: mit den Einheiten von heute darf die Morgenlage nicht wandern.
            val again = morning(data, day, sessionsUntilToday = true)?.recommendation?.morning
            if (again != v) mismatches++
        }

        // ---- Prüfungen ----
        val shares = verdicts.values.sumOf { it.toDouble() / evaluated } * 100
        assertEquals("Ampelanteile summieren zu 100 %", 100.0, shares, 1e-9)
        assertTrue("Morgenlage kennt kein DONE: ${verdicts.keys}", Verdict.DONE !in verdicts.keys)
        assertEquals("kein Tag mit Daten ohne Ergebnis", 0, skippedWithData)
        assertTrue("ausgewertete Tage: $evaluated", evaluated > 0)
        assertEquals("Morgenlage darf von Einheiten des Tages nicht abhängen", 0, mismatches)
        val shareSuppressed = suppressed.toDouble() / evaluated
        println("HRV-Trend unterdrückt: ${"%.1f".format(shareSuppressed * 100)} % der Tage (Wächter 25 %)")
        assertTrue("HRV-Trend unterdrückt an ${"%.1f".format(shareSuppressed * 100)} % der Tage", shareSuppressed < 0.25)

        // ---- Bericht ----
        val total = evaluated.coerceAtLeast(1)
        println("\nVerteilung: " + Verdict.entries.filter { verdicts.containsKey(it) }
            .joinToString { "${it.name} ${verdicts[it]} (${"%.0f".format(verdicts[it]!! * 100.0 / total)} %)" })
        println("Übersprungen (vor dem ersten Wellness-Tag): $skipped; Erzwungene Ruhetage aus der Belastungshistorie: $forced")
        println("Häufigste Gründe:")
        notes.entries.sortedByDescending { it.value }.take(12).forEach { println("  ${it.value.toString().padStart(3)}  ${it.key}") }
    }
}
