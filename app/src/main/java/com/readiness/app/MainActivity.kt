package com.readiness.app

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readiness.app.ui.DashboardScreen
import com.readiness.app.ui.NotifPermission
import com.readiness.app.ui.NotificationExplainDialog
import com.readiness.app.ui.ReadinessTheme
import com.readiness.app.ui.ReadinessViewModel
import com.readiness.app.work.Scheduler

class MainActivity : ComponentActivity() {

    private val vm: ReadinessViewModel by viewModels()
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /** Antippen der Befindens-Erinnerung öffnet direkt die Abfrage. */
    private var openWellbeing by mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_WELLBEING, false)) openWellbeing = true
    }

    companion object { const val EXTRA_OPEN_WELLBEING = "open_wellbeing" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        /* Die App ist immer dunkel: Symbole in der Status- und Navigationsleiste hell
           erzwingen, unabhängig vom Systemschema (sonst dunkle Uhr auf fast schwarzem Grund). */
        enableEdgeToEdge(
            SystemBarStyle.dark(Color.TRANSPARENT),
            SystemBarStyle.dark(Color.TRANSPARENT),
        )
        /* Den Morgenlauf nur von hier und vom Lauf selbst aus planen, nicht aus
           Application.onCreate: die läuft auch, wenn WorkManager den Prozess FÜR den Morgenlauf
           startet. Hier nur sicherstellen, dass ein Lauf existiert; ein wartender Lauf
           wird NICHT verschoben (siehe Scheduler.ensureDaily). */
        Scheduler.ensureDaily(this)
        vm.ensureWellbeingReminder()
        if (intent?.getBooleanExtra(EXTRA_OPEN_WELLBEING, false) == true) openWellbeing = true

        setContent {
            ReadinessTheme {
                val state by vm.state.collectAsStateWithLifecycle()
                // Bei jeder Rückkehr in den Vordergrund prüfen, ob der Stand noch aktuell ist
                LifecycleResumeEffect(Unit) {
                    vm.onResume()
                    onPauseOrDispose {}
                }
                DashboardScreen(
                    state = state,
                    onReload = { vm.refresh() },
                    onSaveSettings = vm::saveSettings,
                    onSetCycles = vm::setCycles,
                    onSetDayEntry = vm::setDayEntry,
                    onAckSettingsLost = vm::acknowledgeSettingsLost,
                    onSaveWellbeing = vm::saveWellbeing,
                    openWellbeingRequest = openWellbeing,
                    onWellbeingRequestHandled = { openWellbeing = false },
                )
                /* Die Frage kommt nur einmal, und zwar nach einer Erklärung. rememberSaveable hält den
                   offenen Dialog bei einer Drehung; „gefragt“ wird vor dem Anzeigen gemerkt (NotifPermission). */
                val ctx = LocalContext.current
                var askNotif by rememberSaveable { mutableStateOf(NotifPermission.needsAsk(ctx)) }
                if (askNotif) NotificationExplainDialog(
                    onAllow = {
                        askNotif = false
                        NotifPermission.markAsked(ctx)
                        notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    },
                    onLater = {
                        askNotif = false
                        NotifPermission.markAsked(ctx)
                    },
                )
            }
        }
    }
}
