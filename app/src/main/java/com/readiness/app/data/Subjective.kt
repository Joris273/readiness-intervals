package com.readiness.app.data

import kotlinx.serialization.Serializable

/**
 * Ein in der App eingetragenes Befinden, Skala wie in intervals.icu: 1 = bestens … 4 = schlecht
 * (an echten Daten über `sleepQuality` gegen den Schlafscore bestätigt: höher ist schlechter).
 *
 * @param synced bereits an intervals.icu übertragen; sonst wird beim nächsten Abruf nachgesendet
 */
@Serializable
data class SubjectiveRecord(
    val fatigue: Int,
    val soreness: Int,
    val stress: Int,
    val mood: Int,
    val motivation: Int,
    val injury: Int = 1,
    val savedAt: Long = 0L,
    val synced: Boolean = false,
) {
    /** Die Felder, wie sie an intervals.icu gehen — nur diese, nie Uhrenwerte. */
    fun fields(): Map<String, Int> = mapOf(
        "fatigue" to fatigue, "soreness" to soreness, "stress" to stress,
        "mood" to mood, "motivation" to motivation, "injury" to injury)

    val valid: Boolean get() = listOf(fatigue, soreness, stress, mood, motivation, injury).all { it in 1..4 }
}

/**
 * Eigene Einträge über die Wellness-Reihe legen. Regel:
 *  – noch NICHT übertragene Einträge gelten immer (sie sind neuer als alles auf dem Server);
 *  – übertragene nur, wo intervals.icu für den Tag (noch) nichts hat. Wer später im Web-Kalender
 *    etwas ändert, behält damit das letzte Wort.
 * Fehlt die Wellness-Zeile des Tages ganz, wird sie angelegt.
 */
object SubjectiveOverlay {
    fun apply(wellness: List<WellnessDto>, local: Map<String, SubjectiveRecord>): List<WellnessDto> {
        if (local.isEmpty()) return wellness
        val byId = wellness.associateBy { it.id }.toMutableMap()
        local.forEach { (date, r) ->
            if (!r.valid) return@forEach
            val w = byId[date]
            val serverHas = w != null && listOf(w.fatigue, w.soreness, w.stress, w.mood, w.motivation).any { it != null }
            if (r.synced && serverHas) return@forEach
            byId[date] = (w ?: WellnessDto(id = date)).copy(
                fatigue = r.fatigue.toDouble(), soreness = r.soreness.toDouble(), stress = r.stress.toDouble(),
                mood = r.mood.toDouble(), motivation = r.motivation.toDouble(), injury = r.injury.toDouble())
        }
        return byId.values.sortedBy { it.id }
    }
}
