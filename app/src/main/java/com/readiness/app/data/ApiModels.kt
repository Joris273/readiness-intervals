package com.readiness.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Transportmodelle der intervals.icu-API. Bewusst getrennt von den Domänenmodellen:
 * die API darf sich ändern, ohne dass die wissenschaftliche Logik angefasst wird.
 * Die Übersetzung übernimmt der Mapper im Repository.
 */

@Serializable
data class WellnessDto(
    val id: String = "",
    val ctl: Double? = null,
    val atl: Double? = null,
    val hrv: Double? = null,
    val restingHR: Double? = null,
    val sleepSecs: Double? = null,
    val sleepScore: Double? = null,
    // Subjektive Angaben, intervals.icu-Skala 1 (bestens) … 4 (schlecht)
    val soreness: Double? = null,
    val fatigue: Double? = null,
    val stress: Double? = null,
    val mood: Double? = null,
    val motivation: Double? = null,
    val injury: Double? = null,
    /** Körpergewicht in kg. Die Waagen-Synchronisation füllt nicht gewogene Tage mit dem Vortageswert auf. */
    val weight: Double? = null,
    /** Körperfett in % — hier nur als Kennzeichen eines ECHTEN Wiegetags genutzt (siehe [weight]). */
    val bodyFat: Double? = null,
    /** Tageslast, die intervals.icu in CTL/ATL einrechnet — nicht jede Sportart zählt dort mit. */
    val ctlLoad: Double? = null,
    /** Je Sportart die aktuelle eFTP des Tages (hier wird nur „Ride" gelesen). */
    val sportInfo: List<SportInfoDto>? = null,
)

@Serializable
data class SportInfoDto(val type: String? = null, val eftp: Double? = null)

@Serializable
data class ActivityDto(
    val id: String = "",
    val type: String? = null,
    val trainer: Boolean? = null,
    @SerialName("start_date_local") val startDateLocal: String? = null,
    @SerialName("moving_time") val movingTime: Double? = null,
    @SerialName("icu_training_load") val trainingLoad: Double? = null,
    @SerialName("icu_intensity") val intensity: Double? = null,
    @SerialName("icu_eftp") val eftp: Double? = null,
    /* Die eFTP EINER Einheit (Leistungsmodell aus ihrer besten Anstrengung). `icu_eftp` liefert
       die API in der Praxis nicht — am echten Abruf fehlte das Feld in allen 991 Aktivitäten,
       der eFTP-Marker hatte nie Daten. */
    @SerialName("icu_pm_ftp") val pmFtp: Double? = null,
    @SerialName("icu_zone_times") val zoneTimes: JsonElement? = null,
    // Schreibvarianten für normalisierte Leistung und Herzfrequenz — die Benennung
    // variiert je nach Datenquelle, ein geratener Name liefert sonst still null.
    @SerialName("icu_weighted_avg_watts") val weightedAvgWatts: Double? = null,
    @SerialName("icu_normalized_watts") val normalizedWatts: Double? = null,
    @SerialName("icu_average_watts") val icuAverageWatts: Double? = null,
    @SerialName("average_watts") val averageWatts: Double? = null,
    @SerialName("average_heartrate") val averageHeartrate: Double? = null,
    @SerialName("icu_average_hr") val icuAverageHr: Double? = null,
    @SerialName("average_hr") val averageHr: Double? = null,
    @SerialName("icu_decoupling") val icuDecoupling: Double? = null,
    val decoupling: Double? = null,
    @SerialName("average_cadence") val averageCadence: Double? = null,
    /** Gekoppelte Kalendereinheit: gesetzt, wenn die Einheit nach einem Plan gefahren wurde. */
    @SerialName("paired_event_id") val pairedEventId: JsonElement? = null,
    /** In intervals.icu als Rennen markiert. */
    val race: Boolean? = null,
) {
    /** Nach Plan gefahren: die Leistung war vorgegeben — kein Maximalversuch. */
    val planned: Boolean
        get() = pairedEventId != null && pairedEventId !is kotlinx.serialization.json.JsonNull
    /**
     * NUR echte normalisierte Leistung. Früher fiel der Wert auf die Durchschnittsleistung
     * zurück — die aerobe Effizienz verglich dann NP/HF mit AP/HF, und weil NP ≥ AP ist,
     * entstand aus dem bloßen Datenfeld ein Scheinunterschied zwischen Einheiten.
     */
    val normalizedPower: Double?
        get() = weightedAvgWatts ?: normalizedWatts
    val avgPower: Double?
        get() = icuAverageWatts ?: averageWatts
    val heartRate: Double?
        get() = averageHeartrate ?: icuAverageHr ?: averageHr
    val decouplingValue: Double?
        get() = icuDecoupling ?: decoupling
    val eftpValue: Double?
        get() = (eftp ?: pmFtp)?.takeIf { it.isFinite() && it > 0 }

    companion object {
        /**
         * IF kommt je nach Quelle als Bruch (0,72) oder als Prozentwert (72). Entschieden
         * wird je ABRUF, nicht je Wert: eine Einzelwert-Heuristik („> 3 heißt Prozent") läse
         * eine sehr lockere Einheit mit 2,5 % als IF 2,5 — die härteste Einheit des Jahres.
         */
        fun intensityIsPercent(all: List<ActivityDto>): Boolean = all.any { (it.intensity ?: 0.0) > 3 }

        val FIELDS = listOf(
            "id", "type", "trainer", "start_date_local", "moving_time",
            "icu_training_load", "icu_intensity", "icu_zone_times", "icu_eftp", "icu_pm_ftp",
            "icu_weighted_avg_watts", "icu_normalized_watts", "icu_average_watts", "average_watts",
            "average_heartrate", "icu_average_hr", "average_hr",
            "icu_decoupling", "decoupling", "average_cadence", "paired_event_id", "race",
        ).joinToString(",")
    }
}

/**
 * Radfahrt mit den Angaben, die nur die VO2max-Schätzung braucht (eigener Abruf, siehe
 * `Vo2maxRepository`). Bewusst nicht in [ActivityDto]: dort würde jedes neue Feld den
 * Rohdaten-Cache aller Nutzer entwerten ([RawBundle.SCHEMA]).
 */
@Serializable
data class RideDto(
    val id: String = "",
    val type: String? = null,
    val trainer: Boolean? = null,
    /** Herkunft. Aktivitäten von „STRAVA“ gibt die API nur als leere Hülle ohne Werte heraus. */
    val source: String? = null,
    @SerialName("start_date_local") val startDateLocal: String? = null,
    @SerialName("moving_time") val movingTime: Double? = null,
    @SerialName("icu_average_watts") val averageWatts: Double? = null,
    @SerialName("average_heartrate") val averageHeartrate: Double? = null,
    /** Höchster Puls. intervals.icu kappt ihn an der hinterlegten HFmax, höher als [maxHr] steht er hier nie. */
    @SerialName("max_heartrate") val topHr: Double? = null,
    @SerialName("average_temp") val averageTemp: Double? = null,
    /** Gewicht und HFmax, wie sie zum Datum der Fahrt galten. */
    @SerialName("icu_weight") val weight: Double? = null,
    @SerialName("athlete_max_hr") val maxHr: Double? = null,
) {
    val indoor: Boolean get() = trainer == true || type == "VirtualRide"
    val fromStrava: Boolean get() = source.equals("STRAVA", ignoreCase = true)
    val hasPower: Boolean get() = (averageWatts ?: 0.0) > 0

    companion object {
        val FIELDS = listOf("id", "type", "trainer", "source", "start_date_local", "moving_time", "icu_average_watts",
            "average_heartrate", "max_heartrate", "average_temp", "icu_weight", "athlete_max_hr").joinToString(",")
    }
}

@Serializable
data class MmpModelDto(val ftp: Double? = null)

@Serializable
data class SportSettingsDto(
    val types: List<String>? = null,
    val type: String? = null,
    val ftp: Double? = null,
    @SerialName("indoor_ftp") val indoorFtp: Double? = null,
    @SerialName("icu_ftp") val icuFtp: Double? = null,
    val eFTPSupported: Boolean? = null,
    @SerialName("mmp_model") val mmpModel: MmpModelDto? = null,
    val lthr: Double? = null,
    @SerialName("max_hr") val maxHr: Double? = null,
)

/**
 * Geplante Einheit aus dem Kalender (`/athlete/{id}/events`, category WORKOUT). Gelesen wird nur,
 * was die Einordnung braucht: Last, Dauer, IF, Zonenzeiten und die Schritte (Zielleistung in %FTP,
 * Trittfrequenz). Die App schreibt nie in den Kalender.
 */
@Serializable
data class EventDto(
    val category: String? = null,
    val type: String? = null,
    val name: String? = null,
    @SerialName("start_date_local") val startDateLocal: String? = null,
    @SerialName("icu_training_load") val trainingLoad: Double? = null,
    /** IF in Prozent (63,2 = 0,632). */
    @SerialName("icu_intensity") val intensity: Double? = null,
    @SerialName("moving_time") val movingTime: Double? = null,
    @SerialName("paired_activity_id") val pairedActivityId: JsonElement? = null,
    @SerialName("workout_doc") val workoutDoc: WorkoutDocDto? = null,
)

@Serializable
data class WorkoutDocDto(
    val zoneTimes: JsonElement? = null,
    val steps: List<WorkoutStepDto>? = null,
)

@Serializable
data class WorkoutStepDto(
    val duration: Double? = null,
    val reps: Int? = null,
    val power: StepTargetDto? = null,
    val cadence: StepTargetDto? = null,
    val steps: List<WorkoutStepDto>? = null,
)

@Serializable
data class StepTargetDto(
    val value: Double? = null,
    val start: Double? = null,
    val end: Double? = null,
    val units: String? = null,
)

/** Athletenprofil `/athlete/{id}`: Zeitzone bestimmt, welcher Kalendertag „heute“ ist. */
@Serializable
data class AthleteProfileDto(
    /** Echte Athleten-Kennung (z. B. „i12345“) — auch dann, wenn mit „0“ abgefragt wurde. */
    val id: String? = null,
    val name: String? = null,
    val timezone: String? = null,
)
