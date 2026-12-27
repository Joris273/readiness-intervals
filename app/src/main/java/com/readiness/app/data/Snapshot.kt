package com.readiness.app.data

import kotlinx.serialization.Serializable

/**
 * Speicherbares Darstellungsmodell. Wird aus dem Domänenergebnis abgebildet, damit die
 * Domäne frei von Serialisierungs-Annotationen bleibt.
 *
 * Dient zugleich als Offline-Cache und als einzige Datenquelle des Homescreen-Widgets —
 * das Widget funkt bewusst nicht selbst.
 */
@Serializable
data class Snapshot(
    /** Hauptzahl = Basiswert (Erholung aus den Messwerten), überall gleich dargestellt: Ring, Widgets, Benachrichtigung. */
    val score: Int? = null,
    val baseScore: Int? = null,
    /** Belastungsabzug (Trainingsverlauf); wird nur klein als „Belastung −n“ angezeigt, wenn > 0. */
    val deduction: Int = 0,
    val word: String = "",
    val colorHex: String = "#8A97A8",
    val recoTitle: String = "",
    val recoText: String = "",
    val dataDate: String = "",
    val updatedAt: Long = 0L,
    val renormalized: Boolean = false,
    val components: List<Component> = emptyList(),
    val tiles: List<Tile> = emptyList(),
    val thresholds: Thresholds = Thresholds(),
    val limits: List<String> = emptyList(),
    val loadNote: String = "",
    val hrvDate: String? = null,
    /** Tag, für den STÖRFAKTOREN eingetragen werden (HRV-Messtag, wenn aktuell, sonst heute). */
    val entryDate: String? = null,
    val confounders: List<String> = emptyList(),
    /** Tag, für den ein NICKERCHEN eingetragen wird: immer der Tag der Auswertung. Fehlt in älteren Dateien. */
    val napDate: String? = null,
    val napMinutesToday: Int = 0,
    /** Einordnung in die eigene Verteilung — ohne sie wirkt jeder Wert pauschal hoch. */
    val scoreContext: String? = null,
    val progression: Progression? = null,
    val chart: List<ChartPoint> = emptyList(),
    /** Gewichtsreihe für das Diagramm; leer, solange kein Gewicht übertragen wird. */
    val weight: List<WeightPoint> = emptyList(),
    /** Hinweis zur heute geplanten Einheit aus dem Kalender; null ohne Plan. */
    val plan: Plan? = null,
    /** Einzeiler zur geplanten Einheit von morgen; null ohne Plan. */
    val planTomorrow: String? = null,
    /** Befinden: heutiger Eintrag, Verlauf der letzten 28 Tage, Auffälligkeiten. */
    val wellbeing: Wellbeing? = null,
    /** Rad-VO2max (Schätzung): Kachel und Detailansicht. Null, solange es dazu nichts zu sagen gibt. */
    val vo2max: Vo2max? = null,
) {
    /**
     * @param tile Kachel in der Übersicht
     * @param unit Einheit hinter dem Wert; leer, solange es keinen gibt
     * @param lines Angaben unter dem Wert in der Detailansicht
     * @param levels gezeigter Stand nach jeder gewerteten Fahrt, älteste zuerst
     * @param rides Fahrten der letzten zwölf Monate, NEUESTE zuerst
     */
    @Serializable data class Vo2max(
        val tile: Tile, val unit: String = "", val lines: List<String> = emptyList(),
        val levels: List<Vo2maxLevel> = emptyList(), val rides: List<Vo2maxRide> = emptyList(),
        val ridesNote: String = "")
    @Serializable data class Vo2maxLevel(val date: String, val value: Double)
    /**
     * @param value Schätzung aus dieser einen Fahrt; null, wenn sie nicht gewertet wurde
     * @param quality „gut“, „mittel“, „gering“ — oder „“ ohne Wert
     * @param note Grund, warum die Fahrt nicht zählt
     */
    @Serializable data class Vo2maxRide(val date: String, val value: Double? = null, val quality: String = "", val note: String = "")
    /**
     * @param today die heutigen Werte je Item (Reihenfolge wie [Wellbeing.ITEMS]); null = nicht angegeben
     * @param rows je Item 28 Tage (ältester zuerst), Werte 1–4 oder null
     */
    @Serializable data class Wellbeing(
        val date: String, val today: List<Int?>, val entered: Boolean,
        val rows: List<WellbeingRow>, val findings: List<String>, val entries28: Int) {
        companion object {
            /** Feldnamen in der Reihenfolge der Abfrage. */
            val ITEMS = listOf("fatigue", "soreness", "stress", "mood", "motivation", "injury")
        }
    }
    @Serializable data class WellbeingRow(val label: String, val cells: List<Int?>, val summary: String)
    /**
     * @param fitLabel „passt“, „mit Anpassung“, „eher nicht“ oder „erledigt“
     * @param short Kurzform für die Morgenmeldung
     */
    @Serializable data class Plan(
        val name: String, val kind: String, val summary: String,
        val fitLabel: String, val colorHex: String, val text: String, val short: String)
    @Serializable data class WeightPoint(val date: String, val kg: Double? = null, val mean7: Double? = null)
    @Serializable data class ChartPoint(
        val date: String, val ctl: Double? = null, val atl: Double? = null,
        val tsb: Double? = null, val hrv: Double? = null, val load: Double = 0.0)
    @Serializable data class Component(
        val id: String, val name: String, val weightPct: Int, val sub: Int?,
        val explanation: String, val colorHex: String)
    @Serializable data class Tile(val label: String, val value: String, val sub: String)
    @Serializable data class Thresholds(
        val outdoorFtp: Int? = null, val indoorFtp: Int? = null, val eftp: Int? = null,
        val lthr: Int? = null, val maxHr: Int? = null, val staleMessage: String? = null,
        /** Outdoor-FTP je Kilogramm (7-Tage-Mittel des Gewichts); null ohne Gewichtsdaten. */
        val ftpPerKg: Double? = null)
    @Serializable data class Row(
        val label: String, val note: String, val value: String,
        val delta: String?, val deltaKind: String, val reason: String?)
    @Serializable data class Progression(
        val ok: Boolean, val windowDays: Int, val cycles: Int,
        val title: String, val text: String, val colorHex: String,
        val chips: List<Chip> = emptyList(),
        val rows: List<Row> = emptyList(),
        val share12: Double? = null, val share3: Double? = null, val share4: Double? = null,
        val zoneHours: Double? = null, val distributionNote: String = "",
        val hint: String = "", val anyThin: Boolean = false)
    @Serializable data class Chip(val key: String, val value: String, val kind: String)
}
