package com.readiness.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Benachrichtigungsfrage: höchstens einmal stellen, und vorher erklären, wozu sie dient.
 *
 * Der Zustand „schon gefragt“ liegt in normalen SharedPreferences (Datei `ui_flags`), nicht im
 * verschlüsselten Speicher: er ist kein Geheimnis, und eine Drehung des Geräts oder ein Neustart
 * darf die Frage nicht erneut auslösen.
 */
object NotifPermission {
    private const val PREFS = "ui_flags"
    private const val KEY_ASKED = "notif_asked"

    /** Erlaubt und im System eingeschaltet. Vor Android 13 genügt die Systemeinstellung allein. */
    fun isGranted(ctx: Context): Boolean = NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    /** Fragen nötig: Android 13 oder neuer, Berechtigung fehlt, und noch nie gefragt. */
    fun needsAsk(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        return !granted && !asked(ctx)
    }

    private fun asked(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ASKED, false)

    /** Vor dem Anzeigen der Erklärung eintragen: egal ob „Erlauben“ oder „Nicht jetzt“. */
    fun markAsked(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ASKED, true).apply()
    }

    /** Benachrichtigungseinstellungen dieser App im System; scheitert das Intent, bleibt es still. */
    fun openSettings(ctx: Context) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(intent) }
    }
}
