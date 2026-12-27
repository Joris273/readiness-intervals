package com.readiness.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.readiness.app.data.AthleteClock
import com.readiness.app.data.MetaStore
import com.readiness.app.data.SecurePrefs
import com.readiness.app.data.Snapshot
import com.readiness.app.data.SubjectiveRecord
import com.readiness.app.data.isCurrentDay
import com.readiness.app.data.standPhrase
import com.readiness.app.domain.AnalysisConfig
import com.readiness.app.repo.ReadinessRepository
import com.readiness.app.repo.RepoProvider
import com.readiness.app.widget.WidgetUpdater
import com.readiness.app.work.Scheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

data class UiState(
    val snapshot: Snapshot? = null,
    val loading: Boolean = false,
    val filling: Boolean = false,
    val error: String? = null,
    val settings: SettingsState = SettingsState(),
    val cacheKb: Long = 0,
    /** Einstellungen und letzter Stand sind gelesen — vorher ist „kein API-Key" noch keine Aussage. */
    val ready: Boolean = false,
    /**
     * Die Einstellungen sind nach einem Keystore-Fehler zurückgesetzt worden (oder laufen im
     * flüchtigen Notbetrieb). Bleibt, bis [ReadinessViewModel.acknowledgeSettingsLost] aufgerufen wird.
     */
    val settingsLost: Boolean = false,
    /** Heutiges Befinden ist eingetragen, aber noch nicht an intervals.icu übertragen. */
    val wellbeingPending: Boolean = false,
    /** Radfahrten werden für die VO2max ausgewertet; den Fortschritt zeigt die Kachel selbst. */
    val ridesFilling: Boolean = false,
)

data class SettingsState(
    val apiKey: String = "", val athlete: String = "0",
    val cycles: Int = 1, val sleepNeed: String = "",
    val widgetAutoUpdate: Boolean = true,
    /** Tägliche Erinnerung an das Befinden und ihre Uhrzeit („HH:mm“). */
    val wellbeingReminder: Boolean = true,
    val wellbeingTime: String = "09:30",
    /** Damit im Zweifel nachprüfbar ist, welcher Stand tatsächlich läuft. */
    val appVersion: String = "",
    /** Demo-Build mit synthetischen Daten — kein API-Key nötig. */
    val demo: Boolean = false,
)

class ReadinessViewModel(app: Application) : AndroidViewModel(app) {

    /* Das Repository öffnet die verschlüsselten Einstellungen (Android Keystore) — das dauert
       spürbar und gehört nicht auf den Hauptthread. Jeder Zugriff auf `repo.settings` läuft
       deshalb über Dispatchers.IO; der Provider liefert danach die fertige Instanz. */
    private val repo: ReadinessRepository get() = RepoProvider.get(getApplication())
    /* Unverschlüsselte Kennzeichen (Zeitzone des Athleten) — für „heute" in der Oberfläche. */
    private val meta = MetaStore(app)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    private var fillJob: Job? = null
    /** Während eines laufenden Ladevorgangs angeforderte Aktualisierung. */
    private var refreshQueued = false

    /** Zeitzone des Athleten (Rückfall: Systemzone) und „heute" darin. */
    private fun zone(): ZoneId = AthleteClock.zoneOf(meta.athleteZone)
    private fun today(): LocalDate = AthleteClock.today(zone())

    init {
        viewModelScope.launch {
            val (snap, settings, kb) = withContext(Dispatchers.IO) {
                Triple(repo.cached(), readSettings(), repo.cacheSizeKb())
            }
            val lost = withContext(Dispatchers.IO) { repo.settingsLost }
            _state.value = _state.value.copy(snapshot = snap, settings = settings, cacheKb = kb,
                ready = true, settingsLost = lost)
            // Beim Start genügt ein wenige Minuten alter Stand; Knopf und Ziehen laden immer neu
            if (settings.apiKey.isNotBlank() || settings.demo) refresh(force = false)
        }
    }

    /**
     * Rückkehr in den Vordergrund. Der Prozess lebt oft über Nacht weiter; ohne diesen Haken
     * bliebe der Stand von gestern stehen. Geladen wird nur bei Tageswechsel oder wenn der
     * angezeigte Stand älter als [ReadinessRepository.START_MAX_AGE_MS] ist.
     *
     * Kein doppelter Abruf beim Kaltstart: solange `init` lädt, ist `loading` gesetzt, und vor
     * dem Ende von `init` ist `ready` noch false. Beides lässt diesen Aufruf ins Leere laufen.
     */
    fun onResume() {
        val s = _state.value
        if (!s.ready || s.loading) return
        if (!(s.settings.apiKey.isNotBlank() || s.settings.demo)) return
        val snap = s.snapshot
        val stale = snap == null || snap.updatedAt <= 0 ||
            System.currentTimeMillis() - snap.updatedAt > ReadinessRepository.START_MAX_AGE_MS ||
            !isCurrentDay(snap.updatedAt, today(), zone())
        if (stale) refresh(force = false)
    }

    /** Beschreibung des bisher angezeigten Standes für Fehlermeldungen; null ohne Stand. */
    private fun shownStand(): String? =
        _state.value.snapshot?.updatedAt?.takeIf { it > 0 }?.let { standPhrase(it, today(), zone()) }

    /** Aufruf nur auf dem IO-Dispatcher (liest den verschlüsselten Speicher). */
    private fun readSettings() = with(repo.settings) {
        SettingsState(apiKey, athlete, cycles,
            InputCheck.sleepNeedText(sleepNeedHours),
            widgetAutoUpdate, wellbeingReminder, wellbeingReminderTime, appVersion(), repo.isDemo)
    }

    /** Versionsname aus dem Paketmanager — verlässlicher als eine gepflegte Konstante. */
    private fun appVersion(): String = runCatching {
        val ctx = getApplication<Application>()
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        "${info.versionName} (${@Suppress("DEPRECATION") info.versionCode})"
    }.getOrDefault("")

    /** @param force true = Rohdaten immer neu aus dem Netz holen */
    fun refresh(force: Boolean = true) {
        if (!_state.value.ready) return
        if (_state.value.loading) {
            // nicht verschlucken: etwa „Speichern & laden" während des Startabrufs
            if (force) refreshQueued = true
            return
        }
        fillJob?.cancel()
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val (snap, _) = withContext(Dispatchers.IO) {
                    repo.refresh(forceNetwork = force, maxAgeMs = ReadinessRepository.START_MAX_AGE_MS)
                }
                _state.value = _state.value.copy(snapshot = snap, loading = false,
                    cacheKb = withContext(Dispatchers.IO) { repo.cacheSizeKb() })
                WidgetUpdater.update(getApplication())
                if (!runQueued()) startBackgroundFill()
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, error = loadErrorText(e, shownStand()))
                runQueued()
            }
        }
    }

    private fun runQueued(): Boolean {
        if (!refreshQueued) return false
        refreshQueued = false
        refresh()
        return true
    }

    /**
     * Nach dem ersten Anzeigen im Hintergrund weiterladen, bis alle Kraftdaten
     * ausgewertet sind. Jeder Schritt lädt nur Streams. Ausgewertet wird alle
     * [SHOW_EVERY] Schritte, damit der Fortschritt sichtbar wird, und am Ende einmal.
     */
    private fun startBackgroundFill() {
        fillJob = viewModelScope.launch {
            _state.value = _state.value.copy(filling = true)
            try {
                /* Ende, sobald nichts mehr offen ist — oder ein Schritt nichts mehr abbaut:
                   dann scheitern die Abrufe, und weitere Runden wären nur dieselben
                   fehlschlagenden Anfragen noch einmal. */
                var open = Int.MAX_VALUE
                var unshown = false
                for (step in 0 until 40) {
                    val left = withContext(Dispatchers.IO) { repo.torqueBatch() }
                    unshown = true
                    if (step % SHOW_EVERY == SHOW_EVERY - 1) {
                        _state.value = _state.value.copy(snapshot = withContext(Dispatchers.IO) { repo.evaluateCurrent() })
                        unshown = false
                    }
                    if (left == 0 || left >= open) break
                    open = left
                    delay(250)
                }
                if (unshown) {
                    _state.value = _state.value.copy(snapshot = withContext(Dispatchers.IO) { repo.evaluateCurrent() })
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                // Nachladen ist bestes Bemühen — ein Fehler darf die Anzeige nicht kippen
            } finally {
                _state.value = _state.value.copy(filling = false)
                WidgetUpdater.update(getApplication())
            }
            fillRides()
        }
    }

    /**
     * Rad-VO2max: neue Fahrten auswerten, nach den Kraftdaten und unabhängig davon, ob die
     * vollständig wurden. Beim ersten Start sind es die Fahrten der letzten zwölf Monate — der Stand
     * erscheint nach dem ersten Schritt, der Verlauf wächst danach mit.
     */
    private suspend fun fillRides() {
        try {
            var open = Int.MAX_VALUE
            var unshown = false
            for (step in 0 until 80) {
                val r = withContext(Dispatchers.IO) { repo.vo2maxBatch() }
                unshown = unshown || r.changed           // Regelfall ohne neue Fahrt: nichts anfassen
                if (r.open > 0) _state.value = _state.value.copy(ridesFilling = true)
                if (unshown && (step == 0 || step % SHOW_EVERY == SHOW_EVERY - 1)) {
                    _state.value = _state.value.copy(snapshot = withContext(Dispatchers.IO) { repo.evaluateCurrent() })
                    unshown = false
                }
                if (r.open == 0 || r.open >= open) break
                open = r.open
                delay(250)
            }
            if (unshown) _state.value = _state.value.copy(snapshot = withContext(Dispatchers.IO) { repo.evaluateCurrent() })
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            // wie beim Nachladen der Kraftdaten: bestes Bemühen
        } finally {
            _state.value = _state.value.copy(ridesFilling = false)
        }
    }

    /**
     * Einstellungen speichern. Auf dem IO-Dispatcher, und erst NACH dem Schreiben wird neu
     * ausgewertet. Wird ein ANDERER Athlet eingetragen, verwirft das Repository dessen lokale
     * Daten und die Anzeige leert sich; ein nur neu eingetragener Schlüssel behält alles.
     */
    fun saveSettings(s: SettingsState) {
        viewModelScope.launch {
            val (accountChanged, settings) = withContext(Dispatchers.IO) {
                val changed = repo.saveAccount(s.apiKey, s.athlete)
                with(repo.settings) {
                    cycles = s.cycles
                    sleepNeedHours = s.sleepNeed.replace(',', '.').toDoubleOrNull()
                    widgetAutoUpdate = s.widgetAutoUpdate
                    wellbeingReminder = s.wellbeingReminder
                    SecurePrefs.parseTime(s.wellbeingTime)?.let { (h, m) ->
                        wellbeingReminderTime = "%02d:%02d".format(java.util.Locale.ROOT, h, m)
                    }
                }
                Scheduler.scheduleWellbeing(getApplication(), repo.settings.wellbeingReminder,
                    repo.settings.wellbeingReminderTime, androidx.work.ExistingWorkPolicy.REPLACE)
                changed to readSettings()
            }
            _state.value = _state.value.copy(settings = settings,
                snapshot = if (accountChanged) null else _state.value.snapshot,
                cacheKb = if (accountChanged) 0 else _state.value.cacheKb)
            if (accountChanged) WidgetUpdater.update(getApplication())
            Scheduler.scheduleWidgetRefresh(getApplication(), s.widgetAutoUpdate)
            refresh()
        }
    }

    /** Hinweis „Einstellungen zurückgesetzt" quittieren. */
    fun acknowledgeSettingsLost() {
        _state.value = _state.value.copy(settingsLost = false)
        viewModelScope.launch(Dispatchers.IO) { repo.acknowledgeSettingsLost() }
    }

    /**
     * Zyklenwechsel: erst die Auswahl sofort sichtbar machen, dann neu auswerten.
     *
     * Der Wechsel ändert nur den Auswertungszeitraum, nicht die Rohdaten. Reicht die
     * bereits geladene Historie tief genug, wird ohne Netzabruf gerechnet — das ist der
     * Unterschied zwischen „spürbar träge" und „sofort".
     */
    fun setCycles(n: Int) {
        viewModelScope.launch {
            val changed = withContext(Dispatchers.IO) {
                if (n == repo.settings.cycles) false else { repo.settings.cycles = n; true }
            }
            if (!changed) return@launch
            fillJob?.cancel()
            _state.value = _state.value.copy(
                settings = _state.value.settings.copy(cycles = n), loading = true, error = null)
            try {
                val (snap, _) = withContext(Dispatchers.IO) { repo.reevaluate() }
                _state.value = _state.value.copy(snapshot = snap, loading = false)
                if (!runQueued()) startBackgroundFill()
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, error = loadErrorText(e, shownStand()))
                runQueued()
            }
        }
    }

    /** Vom App-Start: Befindens-Erinnerung einplanen, eine bereits geplante aber nicht verschieben. */
    fun ensureWellbeingReminder() {
        viewModelScope.launch(Dispatchers.IO) {
            val s = repo.settings
            Scheduler.scheduleWellbeing(getApplication(), s.wellbeingReminder, s.wellbeingReminderTime,
                androidx.work.ExistingWorkPolicy.KEEP)
        }
    }

    /**
     * Befinden speichern: lokal sofort gültig, sofort an intervals.icu senden (scheitert das, wird
     * beim nächsten Abruf nachgesendet), dann ohne Netz neu bewerten. Die Erinnerung von heute
     * entfällt damit von selbst.
     */
    fun saveWellbeing(values: List<Int>) {
        if (values.size != 6) return
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val (snap, synced) = withContext(Dispatchers.IO) {
                    val date = today().toString()
                    val ok = repo.saveSubjective(date, SubjectiveRecord(values[0], values[1], values[2], values[3], values[4], values[5]))
                    repo.reevaluate().first to (ok || repo.isDemo)
                }
                _state.value = _state.value.copy(snapshot = snap, loading = false, wellbeingPending = !synced)
                androidx.core.app.NotificationManagerCompat.from(getApplication())
                    .cancel(com.readiness.app.work.WellbeingReminderWorker.WELLBEING_NOTIFICATION_ID)
                WidgetUpdater.update(getApplication())
                runQueued()
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, error = loadErrorText(e, shownStand()))
                runQueued()
            }
        }
    }

    /** Tageseintrag speichern: Störfaktoren und Powernap gemeinsam, dann neu bewerten. */
    fun setDayEntry(date: String, causes: List<String>, napMinutes: Int) {
        // Das Nickerchen gehört zum Tag der Auswertung, der Störfaktor zum Messtag — die beiden
        // fallen auseinander, solange die heutige HRV-Messung noch fehlt.
        val napDate = _state.value.snapshot?.napDate ?: date
        // Reine Rechenänderung — kein Netzabruf nötig
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val snap = withContext(Dispatchers.IO) {
                    val keep = today().minusDays(AnalysisConfig(repo.settings.cycles).fetchDays.toLong()).toString()
                    repo.settings.setConfounder(date, causes, keep)
                    repo.settings.setNap(napDate, napMinutes, keep)
                    repo.reevaluate().first
                }
                _state.value = _state.value.copy(snapshot = snap, loading = false)
                WidgetUpdater.update(getApplication())
                runQueued()
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, error = loadErrorText(e, shownStand()))
                runQueued()
            }
        }
    }

    private companion object {
        /** Zwischenauswertung beim Nachladen alle so viele Schritte. */
        const val SHOW_EVERY = 5
    }
}
