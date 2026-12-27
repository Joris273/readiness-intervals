package com.readiness.app.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import com.readiness.app.MainActivity
import com.readiness.app.R
import com.readiness.app.data.AppLog
import com.readiness.app.data.SecurePrefs
import com.readiness.app.repo.ReadinessRepository
import com.readiness.app.repo.RepoProvider
import com.readiness.app.widget.ScoreMiniWidgetReceiver
import com.readiness.app.widget.ScoreWidgetReceiver
import com.readiness.app.widget.WidgetUpdater
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Morgendlicher Lauf: Daten holen, bewerten, Widget aktualisieren, benachrichtigen.
 *
 * Zusätzlich werden die Kraft-Streams hier vollständig nachgeladen — auf Android der
 * eigentliche Gewinn gegenüber dem Browser-Prototyp: Der Nutzer sieht morgens fertige
 * Daten, ohne je eine Ladeanzeige erlebt zu haben.
 */
class DailyWorker(private val ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val repo = RepoProvider.get(ctx)
            if (repo.settings.apiKey.isBlank()) {
                /* Kein Erfolg melden, wenn nichts geholt wurde: einmal je Tag sagen, was fehlt.
                   Der nächste Lauf bleibt trotzdem eingeplant. */
                if (!repo.isDemo) notifyKeyMissing(repo)
                runCatching { Scheduler.scheduleDaily(ctx) }
                return@withContext if (repo.isDemo) Result.success() else Result.failure()
            }

            val (_, result) = repo.refresh()
            /* Kraftdaten in Blöcken vervollständigen. Jeder Block nur holt Streams; ausgewertet
               wird EINMAL am Ende. Begrenzt, damit der Job endlich bleibt, und beendet, sobald
               ein Block nichts mehr abbaut (dann scheitern die Abrufe). */
            var open = Int.MAX_VALUE
            for (step in 0 until 40) {
                val left = repo.torqueBatch()
                if (left == 0 || left >= open) break
                open = left
                delay(200)
            }
            val snap = repo.evaluateCurrent()
            WidgetUpdater.update(ctx)

            /* Früh am Morgen sind HRV und Schlaf der Nacht oft noch nicht bei intervals.icu — die Uhr
               überträgt erst nach dem Aufstehen. Eine Meldung aus den Werten von gestern wäre
               eine Aussage über gestern. Deshalb abwarten und später erneut versuchen; erst
               wenn nach mehreren Versuchen nichts kommt, wird mit Kennzeichnung gemeldet. */
            val m = result.metrics
            val measuredToday = listOf(m.hrvAgeDays, m.sleepAgeDays, m.sleepScoreAgeDays, m.rhrAgeDays, m.subjectiveAgeDays)
                .any { it == 0 }
            val morningRun = inputData.getBoolean(KEY_NOTIFY, true)
            val wait = morningRun && !measuredToday && runAttemptCount < WAIT_ATTEMPTS
            if (morningRun && !wait) {
                notify(snap.score, snap.recoTitle + (snap.plan?.let { " · ${it.short}" } ?: "") +
                    (if (snap.wellbeing?.findings?.isNotEmpty() == true) " · Befinden auffällig" else ""), measuredToday)
                // nächsten Lauf wieder auf die feste Uhrzeit legen — sonst wandert er mit jeder Verzögerung nach hinten
                Scheduler.scheduleDaily(ctx)
            }
            evaluateNewRides(repo)
            if (wait) Result.retry() else Result.success()
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            AppLog.w("Morgenlauf fehlgeschlagen (Versuch $runAttemptCount)", e)
            if (runAttemptCount < WAIT_ATTEMPTS) Result.retry() else {
                if (inputData.getBoolean(KEY_NOTIFY, true)) runCatching { Scheduler.scheduleDaily(ctx) }
                Result.failure()
            }
        }
    }

    /**
     * Rad-VO2max: neue Fahrten auswerten, jede nur einmal. Beiwerk des Morgenlaufs und deshalb ganz am
     * Ende — Widget und Meldung sind dann schon draußen, ein Fehler oder der lange erste Durchgang über
     * zwölf Monate hält sie nicht auf. Die Zeit ist begrenzt: bräche das System einen zu langen Lauf ab,
     * käme die Meldung bei der Wiederholung ein zweites Mal. Die neuesten Fahrten kommen zuerst: der
     * aktuelle Stand stimmt auch dann, wenn der Rest des Verlaufs erst beim nächsten Lauf oder Öffnen der
     * App folgt.
     */
    private suspend fun evaluateNewRides(repo: ReadinessRepository) {
        try {
            var changed = false
            withTimeoutOrNull(RIDES_LIMIT_MS) {
                var open = Int.MAX_VALUE
                while (true) {
                    val s = repo.vo2maxBatch()
                    changed = changed || s.changed
                    if (s.open == 0 || s.open >= open) break
                    open = s.open
                    delay(200)
                }
            }
            if (changed) repo.evaluateCurrent()
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            AppLog.w("VO2max-Auswertung im Morgenlauf fehlgeschlagen", e)
        }
    }

    private fun notify(score: Int?, title: String, measuredToday: Boolean) {
        post(SCORE_NOTIFICATION_ID,
            "Zustandsscore ${score ?: "–"}/100",
            if (measuredToday) title else "$title · noch ohne heutige Messwerte")
    }

    /** Einmal je Tag: der Morgenlauf hat keinen API-Key und kann deshalb nichts holen. */
    private fun notifyKeyMissing(repo: ReadinessRepository) {
        val today = repo.athleteToday().toString()
        if (repo.keyMissingNotifiedDay == today) return
        repo.keyMissingNotifiedDay = today
        post(KEY_MISSING_NOTIFICATION_ID, "Readiness", "API-Key fehlt — in den Einstellungen neu eintragen")
    }

    /** Gemeinsamer Kanal und Antippen-Verhalten aller Benachrichtigungen des Morgenlaufs. */
    private fun post(id: Int, title: String, text: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, ctx.getString(R.string.channel_name), NotificationManager.IMPORTANCE_DEFAULT))
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        // Antippen öffnet die App; sie lädt bei Wiederaufnahme selbst nach, falls der Stand alt ist
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_score)
            .setContentTitle(title)
            .setContentText(text)
            // mit Planzeile wird der Text länger als eine Zeile — aufgeklappt vollständig lesbar
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true).build()
        runCatching { NotificationManagerCompat.from(ctx).notify(id, n) }
    }

    companion object {
        const val CHANNEL = "daily_score"
        const val KEY_NOTIFY = "notify"
        private const val SCORE_NOTIFICATION_ID = 1001
        private const val KEY_MISSING_NOTIFICATION_ID = 1002
        /**
         * Wiederholungen nach 30, 60 und 90 Minuten: vom Start um 06:30 also etwa 07:00, 08:00 und 09:30 —
         * spätestens zur Befindens-Erinnerung ist die Meldung da (mit 05:30 waren es vier, bis etwa 10:30).
         */
        const val WAIT_ATTEMPTS = 3
        private const val RIDES_LIMIT_MS = 3 * 60 * 1000L
    }
}

/**
 * Schlanke Aktualisierung nur für die Widgets.
 *
 * Läuft NUR, wenn mindestens ein Widget auf dem Startbildschirm liegt. Rohdaten werden
 * wiederverwendet, solange sie jünger als vier Stunden sind (`ReadinessRepository.refreshLight`);
 * hat die App eben erst geladen, entfällt der Netzabruf ganz. Sonst kommen je Lauf nur wenige
 * Anfragen (Wellness, Aktivitäten, Einstellungen) und höchstens die Streams neuer Einheiten von
 * heute oder gestern. Die volle Historie mit allen Kraft-Streams lädt nur der Morgenlauf.
 *
 * Zum Akkuverbrauch: Der Lauf hält keinen Wakelock und weckt das Gerät nicht zusätzlich auf.
 * WorkManager legt ihn in ohnehin stattfindende Wachphasen; „Netz vorhanden" und „Akku nicht
 * schwach" verhindern Läufe genau dann, wenn sie teuer wären.
 */
class WidgetRefreshWorker(private val ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            if (!hasPlacedWidget(ctx)) return@withContext Result.success()
            val repo = RepoProvider.get(ctx)
            if (repo.settings.apiKey.isBlank() || !repo.settings.widgetAutoUpdate) return@withContext Result.success()
            repo.refreshLight()
            WidgetUpdater.update(ctx)
            Result.success()
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            AppLog.w("Widget-Aktualisierung fehlgeschlagen (Versuch $runAttemptCount)", e)
            if (runAttemptCount < 2) Result.retry() else Result.success()
        }
    }

    /** Liegt mindestens ein Widget auf dem Startbildschirm? Ohne Widget gibt es nichts zu aktualisieren. */
    private fun hasPlacedWidget(ctx: Context): Boolean {
        val awm = AppWidgetManager.getInstance(ctx)
        return listOf(ScoreWidgetReceiver::class.java, ScoreMiniWidgetReceiver::class.java).any { cls ->
            awm.getAppWidgetIds(ComponentName(ctx, cls)).isNotEmpty()
        }
    }
}

/**
 * Erinnerung an das Befinden zur gewählten Uhrzeit (Vorgabe 09:30). Meldet sich nur, wenn für heute
 * noch nichts eingetragen ist — weder in der App noch direkt in intervals.icu. Plant sich danach
 * selbst für den nächsten Tag ein. Kein Netz nötig.
 */
class WellbeingReminderWorker(private val ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val repo = RepoProvider.get(ctx)
        val s = repo.settings
        try {
            if (s.wellbeingReminder && s.apiKey.isNotBlank() && !repo.hasSubjective()) notifyWellbeing()
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            AppLog.w("Befindens-Erinnerung fehlgeschlagen", e)
        }
        // nächster Tag: erst nach Abschluss dieses Laufs (APPEND), damit er sich nicht selbst abbricht
        Scheduler.scheduleWellbeing(ctx, s.wellbeingReminder, s.wellbeingReminderTime, ExistingWorkPolicy.APPEND_OR_REPLACE)
        Result.success()
    }

    private fun notifyWellbeing() {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(DailyWorker.CHANNEL, ctx.getString(R.string.channel_name), NotificationManager.IMPORTANCE_DEFAULT))
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val intent = Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_WELLBEING, true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(ctx, 3, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = "Wie fühlst du dich heute? Sechs Fragen, keine halbe Minute."
        val n = NotificationCompat.Builder(ctx, DailyWorker.CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_score)
            .setContentTitle("Befinden eintragen")
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true).build()
        runCatching { NotificationManagerCompat.from(ctx).notify(WELLBEING_NOTIFICATION_ID, n) }
    }

    companion object { const val WELLBEING_NOTIFICATION_ID = 1003 }
}

object Scheduler {

    /**
     * Befindens-Erinnerung zur Uhrzeit [time] („HH:mm“). Ungültige Zeit → 09:30.
     * @param policy KEEP vom App-Start (eine geplante Erinnerung nie verschieben), REPLACE nach einer
     *   Änderung in den Einstellungen, APPEND_OR_REPLACE aus dem Lauf selbst
     */
    fun scheduleWellbeing(context: Context, enabled: Boolean, time: String, policy: ExistingWorkPolicy) {
        val wm = WorkManager.getInstance(context)
        if (!enabled) { wm.cancelUniqueWork(WELLBEING_WORK); return }
        val (h, m) = SecurePrefs.parseTime(time) ?: SecurePrefs.parseTime(SecurePrefs.DEFAULT_WELLBEING_TIME)!!
        val now = LocalDateTime.now()
        var next = now.withHour(h).withMinute(m).withSecond(0).withNano(0)
        // aus dem Lauf heraus immer der NÄCHSTE Tag, sonst nur, wenn die Uhrzeit heute schon vorbei ist
        if (!next.isAfter(now.plusMinutes(if (policy == ExistingWorkPolicy.APPEND_OR_REPLACE) 60 else 0))) next = next.plusDays(1)
        val delayMs = java.time.Duration.between(now, next).toMillis().coerceAtLeast(0)
        val req = OneTimeWorkRequestBuilder<WellbeingReminderWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()
        wm.enqueueUniqueWork(WELLBEING_WORK, policy, req)
    }

    private const val WELLBEING_WORK = "wellbeing_reminder"

    /** Uhrzeit des Morgenlaufs. Bis Dezember 2026 05:30 — in der Praxis zu früh, jetzt 06:30. */
    const val DAILY_HOUR = 6
    const val DAILY_MINUTE = 30
    private val DAILY_SLOT = "%02d:%02d".format(java.util.Locale.ROOT, DAILY_HOUR, DAILY_MINUTE)

    /**
     * Täglich um [DAILY_HOUR]:[DAILY_MINUTE] Ortszeit, nur mit Netz.
     *
     * Der Zeitpunkt wird als ausdrückliche nächste Laufzeit gesetzt, nicht als Anfangsverzögerung:
     * die gilt nur für den ERSTEN Lauf einer periodischen Aufgabe. Danach zählt WorkManager
     * 24 Stunden ab dem tatsächlichen Lauf — jede Verspätung (kein Netz, Doze, Wiederholung)
     * verschob damit alle folgenden Tage dauerhaft nach hinten. Der Morgenlauf ruft diese
     * Methode nach jedem Abschluss erneut auf und legt sich so selbst wieder auf die feste Uhrzeit.
     */
    fun scheduleDaily(context: Context) {
        enqueueDaily(context, ExistingPeriodicWorkPolicy.UPDATE)
        context.getSharedPreferences(FLAGS, Context.MODE_PRIVATE).edit().putString(KEY_DAILY_SLOT, DAILY_SLOT).apply()
    }

    /**
     * Nur vom App-Start aus: sicherstellen, dass ein Morgenlauf existiert, ihn aber nie
     * verschieben. KEEP lässt einen vorhandenen Lauf unangetastet — auch einen gerade
     * laufenden oder wartenden (Wiederholung nach fehlenden Messwerten). Mit UPDATE hätte
     * jedes Öffnen der App die nächste Laufzeit auf morgen verschoben und die heutige
     * Meldung gestrichen.
     *
     * Ausnahme: Wurde der vorhandene Lauf noch für eine ANDERE Uhrzeit geplant (Update von 05:30
     * auf 06:30), wird er einmalig neu gelegt — sonst liefe er bis zu seinem nächsten Abschluss
     * weiter zur alten Zeit.
     *
     * Restrisiko: Ein bereits vorhandener, aber falsch terminierter Lauf (etwa nach einer
     * Zeitzonenänderung) wird hier nicht korrigiert. Er richtet sich beim nächsten Abschluss
     * über [scheduleDaily] wieder aus.
     */
    fun ensureDaily(context: Context) {
        val flags = context.getSharedPreferences(FLAGS, Context.MODE_PRIVATE)
        if (flags.getString(KEY_DAILY_SLOT, null) != DAILY_SLOT) scheduleDaily(context)
        else enqueueDaily(context, ExistingPeriodicWorkPolicy.KEEP)
    }

    private const val FLAGS = "ui_flags"
    private const val KEY_DAILY_SLOT = "daily_slot"

    private fun enqueueDaily(context: Context, policy: ExistingPeriodicWorkPolicy) {
        val now = LocalDateTime.now()
        var next = now.withHour(DAILY_HOUR).withMinute(DAILY_MINUTE).withSecond(0).withNano(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        val req = PeriodicWorkRequestBuilder<DailyWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.MINUTES)
            .setNextScheduleTimeOverride(next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
            .setInputData(workDataOf(DailyWorker.KEY_NOTIFY to true))
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("daily_score", policy, req)
    }

    /** Widget-Aktualisierung alle sechs Stunden, abschaltbar. */
    fun scheduleWidgetRefresh(context: Context, enabled: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!enabled) { wm.cancelUniqueWork("widget_refresh"); return }
        val req = PeriodicWorkRequestBuilder<WidgetRefreshWorker>(6, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build())
            .setInitialDelay(30, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork("widget_refresh", ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}
