package com.readiness.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.readiness.app.domain.AnalysisConfig
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * Verschlüsselte Einstellungen. Der API-Key liegt AES-verschlüsselt im Android Keystore.
 *
 * Wichtig für die Architektur: Diese Klasse wird NIE aus der Domänenschicht gelesen.
 * Sie erzeugt ein AnalysisConfig-Objekt, das durchgereicht wird — dadurch bleibt die
 * Domäne ohne Android-Abhängigkeit und ohne Emulator testbar.
 */
class SecurePrefs(context: Context) {

    /* true = Notbetrieb: der verschlüsselte Speicher ließ sich nicht herstellen. Die Werte liegen
       dann NUR im Arbeitsspeicher und gehen beim Beenden des Prozesses verloren — der API-Key
       wird in diesem Fall bewusst NICHT unverschlüsselt auf die Platte geschrieben. */
    val degraded: Boolean
    private val prefs: SharedPreferences

    init {
        val meta = MetaStore(context)
        val (opened, memory) = openOrRecover(context, meta)
        prefs = opened
        degraded = memory
    }

    /* Der Keystore-Schlüssel kann unbrauchbar werden (Wiederherstellung auf ein anderes Gerät,
       Herstellerfehler nach einem Systemupdate). Das Öffnen wirft dann bei JEDEM Start — die
       App käme nie wieder hoch. Gestuft und so wenig zerstörend wie möglich:
       1. Öffnen, bei Fehler nach 250 ms ein zweiter Versuch (einmaliger Aussetzer des Keystores
          darf den API-Key nicht kosten — dabei geht nichts verloren).
       2. Erst dann wird die Datei verworfen. Ab hier sind die Einstellungen WEG: das Kennzeichen
          `settingsLost` wird gesetzt und in der App angezeigt, bis es quittiert wird.
       3. Erst wenn auch danach nichts geht, wird der Hauptschlüssel neu erzeugt.
       4. Gelingt auch das nicht, läuft die App im Notbetrieb mit flüchtigen Werten weiter, statt
          bei jedem Start abzustürzen (Startschleife). Auch das setzt das Kennzeichen. */
    private fun openOrRecover(context: Context, meta: MetaStore): Pair<SharedPreferences, Boolean> {
        runCatching { open(context) }.getOrNull()?.let { return it to false }
        AppLog.w("Verschlüsselte Einstellungen ließen sich nicht öffnen — zweiter Versuch")
        Thread.sleep(250)
        runCatching { open(context) }.getOrNull()?.let { return it to false }
        AppLog.w("Verschlüsselte Einstellungen unlesbar — Datei wird verworfen, Einstellungen gehen verloren")
        meta.settingsLost = true
        runCatching { context.deleteSharedPreferences(FILE) }
        runCatching { open(context) }.getOrNull()?.let { return it to false }
        AppLog.w("Hauptschlüssel unbrauchbar — wird neu erzeugt")
        runCatching {
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                .deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
        }
        runCatching { open(context) }.getOrNull()?.let { return it to false }
        AppLog.w("Verschlüsselter Speicher nicht herstellbar — Notbetrieb ohne Speicherung auf der Platte")
        meta.settingsLost = true
        return MemoryPrefs() to true
    }

    /** Kontowechsel: Einstellungen bleiben, nur Athlet-bezogene Verläufe liegen woanders. */
    fun clearNapsAndConfounders() {
        prefs.edit().remove("nap_by_day").remove("confounders").remove("subjective_by_day").apply()
    }

    /** In der App eingetragenes Befinden je Tag (Übertragung an intervals.icu siehe [SubjectiveRecord.synced]). */
    private val subjSerializer = MapSerializer(String.serializer(), SubjectiveRecord.serializer())

    var subjectiveByDay: Map<String, SubjectiveRecord>
        get() = readMapKey("subjective_by_day", subjSerializer)
        set(v) { prefs.edit().putString("subjective_by_day", AppJson.encodeToString(subjSerializer, v)).apply() }

    fun setSubjective(date: String, r: SubjectiveRecord, keepFrom: String) {
        val all = subjectiveByDay.toMutableMap()
        all[date] = r
        subjectiveByDay = all.filterKeys { it >= keepFrom }
    }

    fun markSubjectiveSynced(date: String) {
        val all = subjectiveByDay.toMutableMap()
        all[date]?.let { all[date] = it.copy(synced = true) }
        subjectiveByDay = all
    }

    /** Tägliche Erinnerung an das Befinden. */
    var wellbeingReminder: Boolean
        get() = prefs.getBoolean("wellbeing_reminder", true)
        set(v) { prefs.edit().putBoolean("wellbeing_reminder", v).apply() }

    /** Uhrzeit der Erinnerung als „HH:mm“; Vorgabe 09:30. */
    var wellbeingReminderTime: String
        get() = prefs.getString("wellbeing_time", DEFAULT_WELLBEING_TIME) ?: DEFAULT_WELLBEING_TIME
        set(v) { prefs.edit().putString("wellbeing_time", v).apply() }

    private fun open(context: Context): SharedPreferences {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedSharedPreferences.create(
            context, FILE, key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(v) { prefs.edit().putString("api_key", v.trim()).apply() }

    var athlete: String
        get() = prefs.getString("athlete", "0") ?: "0"
        set(v) { prefs.edit().putString("athlete", v.ifBlank { "0" }).apply() }

    var cycles: Int
        get() = prefs.getInt("cycles", 1).coerceIn(1, 3)
        set(v) { prefs.edit().putInt("cycles", v.coerceIn(1, 3)).apply() }

    var sleepNeedHours: Double?
        get() = prefs.getFloat("sleep_need", 0f).takeIf { it > 0f }?.toDouble()
        set(v) { prefs.edit().apply { if (v != null && v > 0) putFloat("sleep_need", v.toFloat()) else remove("sleep_need") }.apply() }

    /** Powernap-Minuten je Tag: { "2026-07-27": 25 } */
    private val napSerializer = MapSerializer(String.serializer(), Int.serializer())

    var napByDay: Map<String, Int>
        get() = readMapKey("nap_by_day", napSerializer)
        set(v) { prefs.edit().putString("nap_by_day", AppJson.encodeToString(napSerializer, v)).apply() }

    /**
     * Unlesbarer Wert: Rohtext unter „<key>.bad“ sichern und leer liefern. Ohne Sicherung würde
     * der nächste Schreibvorgang (z. B. ein Nickerchen eintragen) alle Tageseinträge ersetzen.
     */
    private fun <V> readMapKey(key: String, ser: KSerializer<Map<String, V>>): Map<String, V> {
        val r = TolerantMap.decode(prefs.getString(key, null), ser)
        r.bad?.let { prefs.edit().putString("$key.bad", it).apply() }
        return r.map
    }

    fun setNap(date: String, minutes: Int, keepFrom: String) {
        val all = napByDay.toMutableMap()
        if (minutes > 0) all[date] = minutes else all.remove(date)
        napByDay = all.filterKeys { it >= keepFrom }
    }

    /** Hintergrund-Aktualisierung des Widgets (Akkuverbrauch bewusst steuerbar). */
    var widgetAutoUpdate: Boolean
        get() = prefs.getBoolean("widget_auto", true)
        set(v) { prefs.edit().putBoolean("widget_auto", v).apply() }

    /**
     * { "2026-07-27": ["alcohol"] } — intervals.icu hat dafür kein Standardfeld.
     *
     * Serializer bewusst EXPLIZIT statt der bequemen einargumentigen Form: diese ist eine
     * reified Erweiterungsfunktion und braucht einen zusätzlichen Import. Fehlt der, löst
     * der Aufruf still auf die zweiargumentige Member-Variante auf und der Compiler
     * meldet einen schwer lesbaren Typfehler statt eines fehlenden Imports.
     */
    private val confSerializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))

    var confounders: Map<String, List<String>>
        get() = readMapKey("confounders", confSerializer)
        set(v) { prefs.edit().putString("confounders", AppJson.encodeToString(confSerializer, v)).apply() }

    fun setConfounder(date: String, causes: List<String>, keepDaysBefore: String) {
        val all = confounders.toMutableMap()
        if (causes.isEmpty()) all.remove(date) else all[date] = causes
        // Einträge außerhalb des Auswertungsfensters verfallen, sonst wächst der Speicher unbegrenzt
        confounders = all.filterKeys { it >= keepDaysBefore }
    }

    fun config(): AnalysisConfig = AnalysisConfig(
        cycles = cycles,
        sleepNeedHours = sleepNeedHours,
        napMinutesByDay = napByDay,
        confounders = confounders,
    )

    companion object {
        private const val FILE = "readiness_secure"
        const val DEFAULT_WELLBEING_TIME = "09:30"

        /** „9:30“, „09:30“ → (9, 30); alles andere null. */
        fun parseTime(s: String): Pair<Int, Int>? {
            val m = Regex("""^\s*(\d{1,2})[:.](\d{2})\s*$""").find(s) ?: return null
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
            return if (h in 0..23 && min in 0..59) h to min else null
        }
    }
}

/**
 * Notbetrieb ohne Speicherung auf der Platte: Werte leben nur im Arbeitsspeicher. Nur die
 * Teile der Schnittstelle, die [SecurePrefs] nutzt, sind sinnvoll umgesetzt.
 */
private class MemoryPrefs : SharedPreferences {
    private val values = HashMap<String, Any>()
    private val listeners = HashSet<SharedPreferences.OnSharedPreferenceChangeListener>()

    @Synchronized override fun getAll(): MutableMap<String, *> = HashMap(values)
    @Synchronized override fun getString(key: String?, defValue: String?): String? = (values[key] as? String) ?: defValue
    @Synchronized override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<*>)?.filterIsInstance<String>()?.toMutableSet() ?: defValues
    @Synchronized override fun getInt(key: String?, defValue: Int): Int = (values[key] as? Int) ?: defValue
    @Synchronized override fun getLong(key: String?, defValue: Long): Long = (values[key] as? Long) ?: defValue
    @Synchronized override fun getFloat(key: String?, defValue: Float): Float = (values[key] as? Float) ?: defValue
    @Synchronized override fun getBoolean(key: String?, defValue: Boolean): Boolean = (values[key] as? Boolean) ?: defValue
    @Synchronized override fun contains(key: String?): Boolean = values.containsKey(key)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        if (listener != null) synchronized(listeners) { listeners.add(listener) }
    }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        synchronized(listeners) { listeners.remove(listener) }
    }

    @Synchronized private fun commit(clearAll: Boolean, changed: Map<String, Any?>, removed: Set<String>) {
        if (clearAll) values.clear()
        removed.forEach { values.remove(it) }
        changed.forEach { (k, v) -> if (v != null) values[k] = v else values.remove(k) }
    }

    private inner class Editor : SharedPreferences.Editor {
        private val changed = HashMap<String, Any?>()
        private val removed = HashSet<String>()
        private var clearAll = false

        private fun put(key: String?, value: Any?): SharedPreferences.Editor {
            if (key != null) { changed[key] = value; removed.remove(key) }
            return this
        }
        override fun putString(key: String?, value: String?): SharedPreferences.Editor = put(key, value)
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = put(key, values?.toSet())
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = put(key, value)
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = put(key, value)
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = put(key, value)
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = put(key, value)
        override fun remove(key: String?): SharedPreferences.Editor {
            if (key != null) { changed.remove(key); removed.add(key) }
            return this
        }
        override fun clear(): SharedPreferences.Editor { clearAll = true; changed.clear(); removed.clear(); return this }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() { this@MemoryPrefs.commit(clearAll, changed.toMap(), removed.toSet()) }
    }
}
