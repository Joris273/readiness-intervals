package com.readiness.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.readiness.app.data.SecurePrefs
import com.readiness.app.data.dayFull
import com.readiness.app.domain.Confounders
import com.readiness.app.work.Scheduler
import java.util.Locale

@Composable
fun SettingsDialog(s: SettingsState, cacheKb: Long, onDismiss: () -> Unit, onSave: (SettingsState) -> Unit) {
    // rememberSaveable: eine Drehung des Geräts darf eingetippte Werte nicht verwerfen
    var key by rememberSaveable { mutableStateOf(s.apiKey) }
    var athlete by rememberSaveable { mutableStateOf(if (s.athlete == "0") "" else s.athlete) }
    var need by rememberSaveable { mutableStateOf(s.sleepNeed) }
    var auto by rememberSaveable { mutableStateOf(s.widgetAutoUpdate) }
    var remind by rememberSaveable { mutableStateOf(s.wellbeingReminder) }
    var remindTime by rememberSaveable { mutableStateOf(s.wellbeingTime) }
    // Der Schlüssel gibt vollen Zugriff auf das Konto — verdeckt, solange man ihn nicht ansehen will
    var showKey by rememberSaveable { mutableStateOf(false) }
    val athleteError = InputCheck.athleteError(athlete)
    val sleepError = InputCheck.sleepError(need)
    val timeError = if (remind && SecurePrefs.parseTime(remindTime) == null) "Uhrzeit als HH:MM, z. B. 09:30" else null
    // Ungültige Eingaben werden nicht stillschweigend verworfen: der Fehler steht am Feld,
    // und Speichern bleibt gesperrt, bis er behoben ist.
    val valid = athleteError == null && sleepError == null && timeError == null
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(enabled = valid, onClick = {
                onSave(s.copy(apiKey = key.trim(), athlete = athlete.trim().ifBlank { "0" },
                    sleepNeed = need.trim(), widgetAutoUpdate = auto,
                    wellbeingReminder = remind, wellbeingTime = remindTime.trim()))
            }) { Text("Speichern & laden") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Abbrechen") } },
        title = { Column {
            Text("Einstellungen")
            if (s.appVersion.isNotBlank())
                Text("Version ${s.appVersion}", color = T.Muted, fontSize = 11.sp)
        } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(key, { key = it }, label = { Text("intervals.icu API-Key") }, singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    trailingIcon = {
                        TextButton({ showKey = !showKey }) { Text(if (showKey) "verbergen" else "zeigen", fontSize = 11.sp) }
                    })
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(athlete, { athlete = it }, label = { Text("Athleten-ID (leer = 0)") }, singleLine = true,
                    isError = athleteError != null,
                    supportingText = { Text(athleteError ?: "Nur Buchstaben und Ziffern, z. B. i12345.", fontSize = 11.sp) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false))
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(need, { need = it }, label = { Text("Schlafbedarf (h/Nacht)") }, singleLine = true,
                    isError = sleepError != null,
                    supportingText = { Text(sleepError ?: "Zwischen 4 und 12 Stunden, leer = aus der Historie.", fontSize = 11.sp) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Text("FTP-Werte werden automatisch aus intervals.icu gelesen.",
                    color = T.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).clickable { auto = !auto },
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(auto, { auto = it })
                    Column {
                        Text("Widget im Hintergrund aktualisieren", fontSize = 13.sp)
                        Text("Alle sechs Stunden, nur mit Netz und bei ausreichendem Akku.",
                            color = T.Muted, fontSize = 11.sp)
                    }
                }
                Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).clickable { remind = !remind },
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(remind, { remind = it })
                    Column {
                        Text("An das Befinden erinnern", fontSize = 13.sp)
                        Text("Nur wenn für heute noch nichts eingetragen ist. Am besten eine Zeit, zu der du " +
                            "schon eine Weile wach bist und noch nicht trainiert hast.", color = T.Muted, fontSize = 11.sp)
                    }
                }
                if (remind) OutlinedTextField(remindTime, { remindTime = it }, label = { Text("Uhrzeit der Erinnerung") },
                    singleLine = true, isError = timeError != null,
                    supportingText = { Text(timeError ?: "HH:MM", fontSize = 11.sp) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.padding(start = 12.dp))
                NotificationRow()
                if (isXiaomiFamily()) BatteryHint()
                if (cacheKb > 0) Text(
                    "Zwischengespeicherte Rohdaten: $cacheKb KB — sie machen App-Start und " +
                        "Zeitraumwechsel ohne Netzabruf möglich.",
                    color = T.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
            }
        })
}

/**
 * Status der Benachrichtigungen mit Weg zur Änderung. Nicht erlaubt → die Systemeinstellungen
 * der App öffnen; dort lässt sich die Berechtigung ändern, die die App selbst nicht mehr fragt.
 */
@Composable
private fun NotificationRow() {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(NotifPermission.isGranted(ctx)) }
    // Nach der Rückkehr aus den Systemeinstellungen den Stand neu lesen
    LifecycleResumeEffect(Unit) {
        granted = NotifPermission.isGranted(ctx)
        onPauseOrDispose {}
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).defaultMinSize(minHeight = 48.dp)
        .clickable(enabled = !granted) { NotifPermission.openSettings(ctx) },
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Morgenmeldung ab ${"%02d:%02d".format(java.util.Locale.ROOT, Scheduler.DAILY_HOUR, Scheduler.DAILY_MINUTE)}", fontSize = 13.sp)
            Text(if (granted) "Benachrichtigungen sind erlaubt."
                else "Nicht erlaubt. Tippen, um das in den Systemeinstellungen zu ändern.",
                color = T.Muted, fontSize = 11.sp)
        }
    }
}

/**
 * Erklärung vor der System-Frage nach der Benachrichtigungserlaubnis. Beide Antworten zählen
 * als „gefragt“; die Frage kommt danach nicht wieder von selbst.
 */
@Composable
fun NotificationExplainDialog(onAllow: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text("Morgenmeldung erlauben?") },
        text = {
            Text("Jeden Morgen ab ${"%02d:%02d".format(java.util.Locale.ROOT, Scheduler.DAILY_HOUR, Scheduler.DAILY_MINUTE)} " +
                "schickt die App eine kurze Meldung mit deinem Zustandsscore, " +
                "damit du den Tag einschätzen kannst, ohne die App zu öffnen. Ohne Erlaubnis bleiben " +
                "App und Widget voll nutzbar, nur die Meldung fehlt.", fontSize = 14.sp)
        },
        confirmButton = { Button(onClick = onAllow) { Text("Erlauben") } },
        dismissButton = { TextButton(onLater) { Text("Nicht jetzt") } },
    )
}

/** Xiaomi, Redmi und POCO: dort stoppt das Betriebssystem Hintergrundläufe standardmäßig. */
private fun isXiaomiFamily(): Boolean {
    val m = Build.MANUFACTURER.lowercase(Locale.ROOT)
    return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")
}

@Composable
private fun BatteryHint() {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(12.dp))
        .background(T.Chip).padding(12.dp)) {
        Text("Xiaomi, Redmi oder POCO", color = T.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text("Die Morgenmeldung und das Widget laufen nur im Hintergrund. Dafür zwei Schalter setzen: " +
            "in der App-Info unter „Ein/Aus“ die Einstellung „Keine Beschränkungen“ wählen, und unter " +
            "„Hintergrund-Autostart“ Readiness einschalten.",
            color = T.Muted, fontSize = 11.5.sp, modifier = Modifier.padding(top = 4.dp))
        OutlinedButton(onClick = { openAppInfo(ctx) }, modifier = Modifier.padding(top = 8.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, T.Line),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = T.Text)) {
            Text("App-Info öffnen (Akku)", fontSize = 13.sp)
        }
        OutlinedButton(onClick = { openAutostart(ctx) }, modifier = Modifier.padding(top = 6.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, T.Line),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = T.Text)) {
            Text("Hintergrund-Autostart öffnen", fontSize = 13.sp)
        }
    }
}

/**
 * App-Info DIESER App: auf HyperOS führt sie mit einem Tippen („Ein/Aus“) zur Akku-Einstellung.
 * Die allgemeine Liste der Akku-Optimierung zeigte am Gerät alle installierten Apps von A bis Z.
 * Scheitert das Intent, bleibt es still. Nie ein Absturz.
 */
private fun openAppInfo(ctx: Context) {
    val detail = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", ctx.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { ctx.startActivity(detail) }.isFailure)
        runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Autostart-Verwaltung der Xiaomi-Sicherheits-App; gibt es sie nicht (oder nicht von außen), die App-Info. */
private fun openAutostart(ctx: Context) {
    val autostart = Intent().setClassName("com.miui.securitycenter",
        "com.miui.permcenter.autostart.AutoStartManagementActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { ctx.startActivity(autostart) }.isFailure) openAppInfo(ctx)
}

@Composable
fun DayEntryCard(date: String, napDate: String?, active: List<String>, napMinutes: Int, onOpen: () -> Unit) {
    val parts = buildList {
        if (napMinutes > 0) add("Nap $napMinutes min")
        if (active.isNotEmpty()) add(active.joinToString(", ") { Confounders.label(it) })
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.Panel)
        .clickable(onClick = onOpen).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                if (parts.isEmpty()) "Tageseintrag: Powernap oder Störfaktor"
                else parts.joinToString(" · "),
                color = if (parts.isEmpty()) T.Text else T.Amber, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (napDate == null || napDate == date) dayFull(date)
                else "Nap für ${dayFull(napDate)} · Störfaktor für die Messung vom ${dayFull(date)}",
                color = T.Muted, fontSize = 11.5.sp)
        }
        Text("▾", color = T.Muted, fontSize = 14.sp)
    }
}

/**
 * Ein Dialog für alles, was den Tag von einem Normaltag unterscheidet — aber in zwei
 * klar getrennten Abschnitten.
 *
 * Ein Powernap gehört nicht in dieselbe Liste wie Alkohol oder Krankheit: Störfaktoren
 * ERKLÄREN eine Absenkung und schließen den Tag aus der Baseline aus, ein Nickerchen
 * ergänzt dagegen die Schlafbilanz. Beides in eine Auswahlliste zu werfen, würde zwei
 * gegensätzliche Bedeutungen vermischen. Gemeinsam ist ihnen nur, dass sie tagesbezogen
 * sind — deshalb ein Dialog, zwei Abschnitte.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DayEntryDialog(
    date: String, napDate: String?, active: List<String>, napMinutes: Int,
    onDismiss: () -> Unit, onSave: (List<String>, Int) -> Unit,
) {
    val split = napDate != null && napDate != date
    val sel = rememberSaveable(saver = listSaver<SnapshotStateList<String>, String>(
        save = { it.toList() }, restore = { it.toMutableStateList() })) {
        active.toMutableStateList()
    }
    var nap by rememberSaveable { mutableStateOf(napMinutes) }
    // Feste Stufen statt Tastatureingabe: ein Tippen genügt, und Nickerchen sind ohnehin
    // keine minutengenaue Größe.
    val steps = listOf(0, 15, 20, 30, 45, 60, 90)

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { Button({ onSave(sel.toList(), nap) }) { Text("Speichern") } },
        dismissButton = { TextButton(onDismiss) { Text("Abbrechen") } },
        title = { Text(if (split) "Tageseintrag" else "Eintrag für ${dayFull(date)}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("POWERNAP", color = T.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text((if (split) "Zählt zur Schlafbilanz von heute (${dayFull(napDate!!)}). "
                      else "Zählt zur Schlafbilanz dieses Tages. ") + "intervals.icu erfasst Nickerchen nicht.",
                    color = T.Muted, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    steps.forEach { v ->
                        val on = nap == v
                        // Berührungsfläche mindestens 48 dp hoch und breit
                        Box(
                            Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(if (on) T.Green else T.Chip)
                                .clickable { nap = v }
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                if (v == 0) "keiner" else "$v min",
                                color = if (on) T.Bg else T.Text, fontSize = 12.5.sp,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text("STÖRFAKTOR", color = T.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text((if (split) "Gilt für die letzte Messung vom ${dayFull(date)} — die heutige liegt noch nicht vor. " else "") +
                    "Bekannte, nicht trainingsbedingte Ursachen einer HRV-Absenkung. Der Wert bleibt " +
                    "im Score sichtbar, wird aber nicht als Trainingsüberlastung gedeutet und aus " +
                    "Baseline und Bandbreite ausgeschlossen.",
                    color = T.Muted, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                Confounders.ALL.forEach { c ->
                    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).clickable {
                        if (sel.contains(c.key)) sel.remove(c.key) else sel.add(c.key)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(sel.contains(c.key), { if (it) sel.add(c.key) else sel.remove(c.key) })
                        Text(c.label, fontSize = 13.sp,
                            fontWeight = if (sel.contains(c.key)) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        })
}
