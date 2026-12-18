package com.readiness.app.data

import android.content.Context
import com.readiness.app.domain.SteadyBlock
import com.readiness.app.domain.TorqueMetrics
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import java.io.File

/** Offline-Cache des letzten Ergebnisses; zugleich Datenquelle des Widgets. */
class SnapshotStore(context: Context) {
    private val file = File(context.filesDir, "snapshot.json")
    fun save(s: Snapshot) {
        AppLog.attempt("Snapshot speichern") { AtomicWrite.write(file, AppJson.encodeToString(Snapshot.serializer(), s)) }
    }
    fun load(): Snapshot? = AppLog.attempt("Snapshot lesen") {
        if (file.exists()) AppJson.decodeFromString(Snapshot.serializer(), file.readText()) else null
    }.getOrNull()

    /** Kontowechsel: der Stand gehört zum alten Konto. */
    fun clear() { runCatching { file.delete() } }
}

/**
 * Ergebnis des toleranten Lesens einer JSON-Map. `bad` ist der unlesbare Rohtext (sonst null);
 * er wird vom Aufrufer gesichert, bevor der nächste Schreibvorgang die Quelle ersetzt.
 */
class TolerantRead<V>(val map: Map<String, V>, val bad: String?)

object TolerantMap {
    /** Leer oder fehlend ist KEIN Fehler; nur ein Parsefehler liefert `bad`. */
    fun <V> decode(raw: String?, ser: KSerializer<Map<String, V>>): TolerantRead<V> {
        if (raw.isNullOrBlank()) return TolerantRead(emptyMap(), null)
        return try {
            TolerantRead(AppJson.decodeFromString(ser, raw), null)
        } catch (e: Exception) {
            AppLog.w("Verlauf unlesbar — Rohwert wird gesichert", e)
            TolerantRead(emptyMap(), raw)
        }
    }
}

/**
 * Kleine Kennzeichen ohne Geheimnisse (Tagesmarken, Zeitzone, Hinweis auf verlorene
 * Einstellungen). Bewusst NICHT verschlüsselt, damit sie auch dann lesbar sind, wenn der
 * verschlüsselte Speicher gerade nicht geöffnet werden kann.
 */
class MetaStore(context: Context) {
    private val p = context.getSharedPreferences("readiness_meta", Context.MODE_PRIVATE)

    /** Einstellungen wurden nach einem Keystore-Fehler zurückgesetzt und noch nicht quittiert. */
    var settingsLost: Boolean
        get() = p.getBoolean("settings_lost", false)
        set(v) { p.edit().putBoolean("settings_lost", v).apply() }

    /** Zeitzone des Athletenprofils (IANA-Name, z. B. „Europe/Berlin“). */
    var athleteZone: String?
        get() = p.getString("athlete_zone", null)
        set(v) { p.edit().apply { if (v.isNullOrBlank()) remove("athlete_zone") else putString("athlete_zone", v) }.apply() }

    /** Kennung des Athleten, zu dem Verlauf, Kraft-Cache und Tageseinträge gehören. */
    var athleteId: String?
        get() = p.getString("athlete_id", null)
        set(v) { p.edit().apply { if (v.isNullOrBlank()) remove("athlete_id") else putString("athlete_id", v) }.apply() }

    /** Tag, an dem die Feldnamen-Stichprobe zuletzt lief (höchstens einmal je Tag). */
    var fieldSampleDay: String?
        get() = p.getString("field_sample_day", null)
        set(v) { p.edit().putString("field_sample_day", v).apply() }

    /** Tag, an dem der Hinweis „API-Key fehlt“ zuletzt als Benachrichtigung kam. */
    var keyMissingNotifiedDay: String?
        get() = p.getString("key_missing_notified_day", null)
        set(v) { p.edit().putString("key_missing_notified_day", v).apply() }
}

@Serializable
data class TorqueEntry(
    val d60: Int? = null, val n60: Int = 0,
    val d300: Int? = null, val n300: Int = 0,
    val d600: Int? = null, val n600: Int = 0,
    val p300: Int? = null,
    val ef: Double? = null, val efW: Int? = null, val efHr: Int? = null,
    val t30: Double? = null, val rs: Boolean = false,
    /** Sekunden Drehmomentarbeit (≥85 % FTP bei ≤70 rpm) und die FTP, gegen die gezählt wurde; null = nicht bestimmt. */
    val tw: Int? = null, val twFtp: Int? = null,
    /** Gleichmäßige Blöcke je [watts, hr, sekunden, startminute] — kompakt, rund 16 Byte je Block. */
    val sb: List<List<Int>> = emptyList(),
) {
    fun toDomain() = TorqueMetrics(d60, n60, d300, n300, d600, n600, p300, ef, efW, efHr, t30, rs,
        sb.mapNotNull { if (it.size >= 4) SteadyBlock(it[0], it[1], it[2], it[3]) else null })
    companion object {
        fun from(t: TorqueMetrics) = TorqueEntry(
            t.d60, t.n60, t.d300, t.n300, t.d600, t.n600, t.p300,
            t.efficiency, t.efficiencyW, t.efficiencyHr, t.peakTorque30s, t.resampled,
            sb = t.blocks.map { listOf(it.watts, it.hr, it.seconds, it.startMin) })
    }
}

@Serializable
private data class TorqueFile(val v: Int = TorqueStore.VERSION, val d: Map<String, TorqueEntry> = emptyMap())

/**
 * Kraftkennwerte je Aktivität, einmalig berechnet und dauerhaft gespeichert.
 *
 * Der Grund für den Cache: Streams haben bei intervals.icu keinen Sammel-Endpunkt — es
 * ist eine Anfrage JE Einheit. Ohne Cache müsste bei jedem Start die gesamte Historie
 * erneut übertragen werden. Rund 60 Byte je Einheit, damit auch bei drei Zyklen
 * unkritisch.
 *
 * Der Inhalt bleibt nach dem ersten Lesen im Arbeitsspeicher. Jede Auswertung hat die Datei
 * sonst neu eingelesen und — auch ohne Änderung — mit fsync neu geschrieben, beim Nachladen
 * der Kraftdaten bis zu vierzigmal hintereinander. Es gibt genau eine Instanz je Prozess, und
 * alle Zugriffe laufen unter dem Mutex des Repositorys.
 */
class TorqueStore(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "torque.json"))

    private var mem: MutableMap<String, TorqueEntry>? = null

    @Synchronized
    fun load(): MutableMap<String, TorqueEntry> = mem ?: read().also { mem = it }

    /** Kontowechsel: alle Kraftdaten verwerfen, auch die im Arbeitsspeicher. */
    @Synchronized
    fun clear() {
        mem = null
        runCatching { file.delete() }
    }

    private fun read(): MutableMap<String, TorqueEntry> {
        if (!file.exists()) return mutableMapOf()
        return try {
            val f = AppJson.decodeFromString(TorqueFile.serializer(), file.readText())
            if (f.v != VERSION) mutableMapOf() else f.d.toMutableMap()   // Strukturwechsel: verwerfen
        } catch (e: Exception) {
            /* Unlesbar: zur Diagnose beiseitelegen statt still zu überschreiben. */
            AppLog.w("Kraft-Cache unlesbar, gesichert als torque.json.bad", e)
            runCatching { file.copyTo(File(file.parentFile, "torque.json.bad"), overwrite = true) }
            mutableMapOf()
        }
    }

    /** Nur aufrufen, wenn sich der Inhalt tatsächlich geändert hat. */
    @Synchronized
    fun save(d: Map<String, TorqueEntry>) {
        AppLog.attempt("Kraft-Cache speichern") {
            AtomicWrite.write(file, AppJson.encodeToString(TorqueFile.serializer(), TorqueFile(VERSION, d)))
        }
    }

    /* 4: Spitzendrehmoment über gemessene Sekunden gemittelt, Drehmomentarbeit je Einheit.
       5: gleichmäßige Blöcke für den Puls bei gleicher Leistung — einmaliger Neuaufbau. */
    companion object { const val VERSION = 5 }
}
