package com.readiness.app.data

import android.content.Context
import com.readiness.app.domain.CyclingVo2max
import com.readiness.app.domain.Vo2maxStatus
import kotlinx.serialization.Serializable
import java.io.File

/** Ergebnis einer ausgewerteten Fahrt. Rund 140 Byte; der Stream selbst wird nicht aufgehoben. */
@Serializable
data class Vo2maxEntry(
    /** Beginn in der Ortszeit des Athleten („2026-07-27T09:30:00“): Reihenfolge und Kalendertag. */
    val t: String,
    val s: Vo2maxStatus,
    /** Rohwert der Fahrt, Zahl der Fenster, mittlere HF als Anteil der HFmax. */
    val raw: Double? = null,
    val n: Int = 0,
    val hr: Double? = null,
    /** Gewicht (kg) und HFmax, mit denen gerechnet wurde. */
    val kg: Double? = null,
    val hm: Double? = null,
    /** Höchster Puls der Fahrt; null, wenn er sich nicht belastbar bestimmen ließ. */
    val top: Double? = null,
)

@Serializable
data class Vo2maxFile(
    /** Stand des Verfahrens. Ein anderer Stand entwertet alle Einträge: die Fahrten werden neu ausgewertet. */
    val v: Int = CyclingVo2max.VERSION,
    /** Die Fahrten der letzten zwölf Monate sind einmal vollständig durchgegangen. */
    val complete: Boolean = false,
    val d: Map<String, Vo2maxEntry> = emptyMap(),
)

/**
 * Auswertungen der Radfahrten, je Fahrt genau eine.
 *
 * Wie beim Kraft-Cache gilt: Streams haben keinen Sammel-Endpunkt, eine Anfrage je Fahrt. Deshalb
 * bleibt jedes Ergebnis dauerhaft gespeichert — auch das Ergebnis „nicht verwertbar“.
 */
class Vo2maxStore(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "vo2max.json"))

    private val bad = File(file.parentFile, file.name + ".bad")
    private var mem: Vo2maxFile? = null

    @Synchronized
    fun load(): Vo2maxFile = mem ?: read().also { mem = it }

    private fun read(): Vo2maxFile {
        if (!file.exists()) return Vo2maxFile()
        return try {
            val f = AppJson.decodeFromString(Vo2maxFile.serializer(), file.readText())
            if (f.v == CyclingVo2max.VERSION) f else Vo2maxFile()       // anderes Verfahren: neu auswerten
        } catch (e: Exception) {
            AppLog.w("VO2max-Auswertungen unlesbar — gesichert als ${bad.name}", e)
            runCatching { file.copyTo(bad, overwrite = true) }
            Vo2maxFile()
        }
    }

    /** Nur aufrufen, wenn sich der Inhalt geändert hat. */
    @Synchronized
    fun save(f: Vo2maxFile) {
        mem = f
        AppLog.attempt("VO2max-Auswertungen speichern") {
            AtomicWrite.write(file, AppJson.encodeToString(Vo2maxFile.serializer(), f))
        }
    }

    /** Kontowechsel: die Fahrten gehören einem anderen Athleten. */
    @Synchronized
    fun clear() {
        mem = null
        runCatching { file.delete() }
        runCatching { bad.delete() }
    }
}
