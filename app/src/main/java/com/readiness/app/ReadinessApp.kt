package com.readiness.app

import android.app.Application
import com.readiness.app.data.AppLog
import com.readiness.app.repo.RepoProvider
import com.readiness.app.work.Scheduler
import kotlin.concurrent.thread

class ReadinessApp : Application() {
    override fun onCreate() {
        super.onCreate()
        /* Nicht auf dem Hauptthread: die Einstellungen liegen verschlüsselt im Android
           Keystore, ihr Öffnen kostet spürbar Zeit — und diese Methode läuft bei JEDEM
           Prozessstart, auch wenn nur ein Hintergrundlauf ansteht. Gelesen wird über die eine
           Repository-Instanz des Prozesses statt über eine zweite, eigene. */
        thread(name = "readiness-init") {
            AppLog.attempt("Widget-Aktualisierung planen") {
                Scheduler.scheduleWidgetRefresh(this, RepoProvider.get(this).settings.widgetAutoUpdate)
            }
        }
    }
}
