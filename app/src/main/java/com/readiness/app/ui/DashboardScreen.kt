package com.readiness.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.saveable.rememberSaveable
import com.readiness.app.data.Snapshot
import com.readiness.app.data.dayFull
import com.readiness.app.data.isCurrentDay
import com.readiness.app.data.standPhrase
import com.readiness.app.domain.AnalysisConfig
import com.readiness.app.domain.Confounders
import java.time.LocalDate
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    state: UiState,
    onReload: () -> Unit,
    onSaveSettings: (SettingsState) -> Unit,
    onSetCycles: (Int) -> Unit,
    onSetDayEntry: (String, List<String>, Int) -> Unit,
    onAckSettingsLost: () -> Unit = {},
    onSaveWellbeing: (List<Int>) -> Unit = {},
    /** Antippen der Befindens-Erinnerung: Abfrage direkt öffnen. */
    openWellbeingRequest: Boolean = false,
    onWellbeingRequestHandled: () -> Unit = {},
) {
    // rememberSaveable: offene Dialoge und aufgeklappte Abschnitte überstehen eine Drehung
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showConfounder by rememberSaveable { mutableStateOf(false) }
    var showWellbeing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(openWellbeingRequest) {
        if (openWellbeingRequest) { showWellbeing = true; onWellbeingRequestHandled() }
    }
    var progOpen by rememberSaveable { mutableStateOf(false) }
    var showVo2max by rememberSaveable { mutableStateOf(false) }
    val snap = state.snapshot
    val today = LocalDate.now()

    /* Tippen auf den Kompaktstreifen soll zur Detailkarte springen. Der naive Weg über
       gemerkte Y-Koordinaten geht schief, sobald sich darüber liegende Karten in der Höhe
       ändern — etwa wenn die Zusammensetzung aufgeklappt ist oder eine Warnzeile
       erscheint. BringIntoViewRequester rechnet die Position zum Zeitpunkt des Aufrufs
       aus und trifft deshalb immer. */
    val bring = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()

    /* Die Activity zeichnet bewusst randlos (enableEdgeToEdge), damit der Hintergrund
       bis unter Status- und Navigationsleiste durchläuft. Ohne Inset-Einrückung liegt
       die Kopfzeile dann aber UNTER der Uhr und der Akkuanzeige — die Schaltflächen
       sind dort weder sichtbar noch antippbar, weil die Systemleiste die Berührung
       abfängt. Deshalb: Hintergrund über die volle Fläche, Inhalt eingerückt.
       safeDrawing deckt Statusleiste, Navigationsleiste und Display-Aussparung
       (Notch/Punch-Hole) gemeinsam ab. */
    /* Ziehen zum Aktualisieren ist auf Android die erwartete Geste. Sie ersetzt das
       Symbol nicht, sondern ergänzt es — und liefert nebenbei die Rückmeldung, die beim
       reinen Symboldruck gefehlt hat. */
    /* Der Indikator gehört zur GESTE, nicht zum Ladevorgang. Bindet man ihn an den
       allgemeinen Ladezustand, erscheint er auch beim Start, beim Zyklenwechsel und beim
       Speichern eines Tageseintrags — dort hat er nichts verloren und wirkt wie ein
       Fehler. Deshalb ein eigener Zustand, der nur beim Ziehen gesetzt und mit dem Ende
       des Ladens zurückgenommen wird. */
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(state.loading) { if (!state.loading) pulled = false }

    /* Der Indikator sitzt am oberen Rand der Geste. Liegt dieser Rand unter der Statusleiste,
       startet der Indikator im Bereich von Uhr und Kameraloch. Deshalb beginnt die Geste unterhalb
       der oberen Systemleiste; der Hintergrund bleibt aber die volle Fläche. */
    PullToRefreshBox(
        isRefreshing = pulled && state.loading,
        onRefresh = { pulled = true; onReload() },
        // Hintergrund zuerst (volle Fläche), dann die obere Einrückung: der Indikator startet darunter
        modifier = Modifier.fillMaxSize().background(T.Bg)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            // Unter der Detailansicht bleibt die Übersicht liegen (Scrollstand), für Vorleseprogramme aber unsichtbar
            .then(if (showVo2max) Modifier.clearAndSetSemantics {} else Modifier),
    ) {
        Column(
            Modifier.fillMaxSize()
                // oben schon eingerückt (PullToRefreshBox), hier nur Seiten und Unterkante
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            // Kopfzeile mit etwas Abstand nach oben; IconButton liefert bereits 48 dp
            // Grundfläche, was der empfohlenen Mindestgröße für Berührungsziele entspricht.
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Readiness", color = T.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton({ showSettings = true }) { Icon(Icons.Filled.Settings, "Einstellungen", tint = T.Text) }
                /* Sichtbare Rückmeldung: das Symbol dreht sich, solange gearbeitet wird. Die
                   Animation existiert NUR in dieser Zeit — eine dauerhaft laufende hält den
                   Bildtakt auch im Leerlauf wach, solange die App offen ist. Gelesen wird der
                   Winkel erst beim Zeichnen (graphicsLayer), nicht bei jeder Neuzusammensetzung. */
                val busy = state.loading || state.filling || state.ridesFilling
                IconButton(onReload, enabled = !state.loading) {
                    if (busy) {
                        val spin = rememberInfiniteTransition(label = "spin")
                        val angle = spin.animateFloat(
                            initialValue = 0f, targetValue = 360f,
                            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
                            label = "angle")
                        Icon(Icons.Filled.Refresh, "Neu laden", tint = T.Green,
                            modifier = Modifier.graphicsLayer { rotationZ = angle.value })
                    } else Icon(Icons.Filled.Refresh, "Neu laden", tint = T.Text)
                }
            }

            /* Einstellungen nach einem Keystore-Fehler verloren: ohne diesen Hinweis bliebe nur
               „API-Key fehlt" stehen, und niemand wüsste, warum. Tippen öffnet die Einstellungen
               und quittiert den Hinweis. */
            if (state.settingsLost) {
                Spacer(Modifier.height(12.dp))
                Box(Modifier.clip(RoundedCornerShape(12.dp))
                    .clickable(onClickLabel = "Einstellungen öffnen") { onAckSettingsLost(); showSettings = true }) {
                    Banner("Die gespeicherten Einstellungen ließen sich nicht mehr entschlüsseln und wurden " +
                        "zurückgesetzt. Bitte API-Key und Athleten-ID neu eintragen — hier tippen.", T.Red)
                }
            }

            // Fehler und veralteter Stand stehen OBEN: am Seitenende übersieht man sie
            state.error?.let {
                Spacer(Modifier.height(12.dp))
                Banner(it, T.Red)
            }
            if (snap != null && !isCurrentDay(snap.updatedAt, today)) {
                Spacer(Modifier.height(12.dp))
                Banner("Angezeigter Stand: ${standPhrase(snap.updatedAt, today)} — nicht von heute.", T.Amber)
            }

            if (state.ready && state.settings.apiKey.isBlank() && !state.settings.demo) {
                Spacer(Modifier.height(12.dp))
                Card2 { Text("Trage zuerst deinen intervals.icu-API-Key unter ⚙ ein.", color = T.Text, fontSize = 14.sp) }
            }

            snap?.thresholds?.staleMessage?.let {
                Spacer(Modifier.height(12.dp))
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(T.Amber.copy(alpha = .12f)).padding(12.dp)) {
                    Text("⚠ $it", color = T.Amber, fontSize = 12.5.sp)
                }
            }

            // Befinden zuerst, solange es fehlt: es ändert Score und Ampel darunter
            if (snap?.wellbeing != null && !snap.wellbeing.entered) {
                Spacer(Modifier.height(12.dp))
                WellbeingPrompt(state.wellbeingPending) { showWellbeing = true }
            }
            snap?.wellbeing?.findings?.takeIf { it.isNotEmpty() }?.let {
                Spacer(Modifier.height(12.dp))
                WellbeingAlert(it)
            }

            Spacer(Modifier.height(12.dp))
            ScoreCard(snap)

            // Schwellenwerte direkt unter dem Zustand — sie ordnen alle Zonenangaben ein
            snap?.thresholds?.let {
                Spacer(Modifier.height(10.dp))
                ThresholdChips(it)
            }

            Spacer(Modifier.height(12.dp))
            snap?.let { RecoCard(it) }
            // Hinweis zur geplanten Einheit direkt unter der Empfehlung — beide beantworten „was heute?“
            if (snap?.plan != null || snap?.planTomorrow != null) {
                Spacer(Modifier.height(12.dp))
                PlanCard(snap.plan, snap.planTomorrow)
            }
            snap?.progression?.let {
                Spacer(Modifier.height(12.dp))
                ProgressionStrip(it) {
                    progOpen = true
                    scope.launch { bring.bringIntoView() }
                }
            }
            Spacer(Modifier.height(12.dp))
            snap?.let { TileGrid(it.tiles, it.vo2max) { showVo2max = true } }

            // entryDate fehlt nur in einem Snapshot, den eine ältere Version gespeichert hat
            if (snap != null) (snap.entryDate ?: snap.hrvDate)?.let { date ->
                Spacer(Modifier.height(12.dp))
                DayEntryCard(date, snap.napDate, snap.confounders, snap.napMinutesToday) { showConfounder = true }
            }

            snap?.wellbeing?.let { w ->
                Spacer(Modifier.height(12.dp))
                WellbeingHistoryCard(w, state.wellbeingPending) { showWellbeing = true }
            }

            snap?.progression?.let {
                Spacer(Modifier.height(12.dp))
                Box(Modifier.bringIntoViewRequester(bring)) {
                    ProgressionCard(it, progOpen, { progOpen = !progOpen }, onSetCycles)
                }
            }

            // Verlaufsdiagramme
            snap?.chart?.takeIf { it.size >= 2 }?.let { pts ->
                Spacer(Modifier.height(12.dp))
                TsbHrvChart(pts)
                Spacer(Modifier.height(12.dp))
                LoadChart(pts)
            }
            // Gewicht: nur, wenn es übertragen wird und genug Wiegetage für einen Verlauf da sind
            snap?.weight?.takeIf { pts -> pts.count { it.kg != null } >= 2 }?.let { pts ->
                Spacer(Modifier.height(12.dp))
                WeightChart(pts)
            }

            if (state.loading) { Spacer(Modifier.height(14.dp)); Centered("Lade Daten …", T.Muted) }
            else if (state.filling) { Spacer(Modifier.height(14.dp)); Centered("Kraftdaten werden im Hintergrund ergänzt …", T.Faint) }

            Spacer(Modifier.height(24.dp))
            /* Version direkt in der Fußzeile, nicht nur im Einstellungsdialog.
               Ein falsch installierter Stand hat schon zweimal zu einer Fehlersuche am
               Modell geführt, obwohl schlicht eine ältere APK lief. Die Zahl gehört
               dorthin, wo man sie ohne Suchen sieht. */
            Centered("Readiness ${state.settings.appVersion} · " +
                (if (state.settings.demo) "Demo mit synthetischen Daten" else "Datenquelle intervals.icu") +
                " · kein Medizinprodukt", T.Faint, 11.sp)
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showVo2max) snap?.vo2max?.let { Vo2maxScreen(it) { showVo2max = false } }
    // Stand ohne VO2max: Ansicht schließen, sonst ginge sie beim nächsten Wert ungefragt wieder auf
    val nothingToShow = snap != null && snap.vo2max == null
    LaunchedEffect(nothingToShow) { if (nothingToShow) showVo2max = false }

    if (showSettings) SettingsDialog(state.settings, state.cacheKb, { showSettings = false }) { showSettings = false; onSaveSettings(it) }
    val entryDate = snap?.entryDate ?: snap?.hrvDate
    if (showConfounder && snap != null && entryDate != null)
        DayEntryDialog(entryDate, snap.napDate, snap.confounders, snap.napMinutesToday, { showConfounder = false }) { causes, nap ->
            showConfounder = false; onSetDayEntry(entryDate, causes, nap)
        }
    if (showWellbeing && snap != null)
        WellbeingDialog(snap.wellbeing?.today.orEmpty(), { showWellbeing = false }) { v ->
            showWellbeing = false; onSaveWellbeing(v)
        }
}

@Composable private fun Centered(t: String, c: androidx.compose.ui.graphics.Color, size: androidx.compose.ui.unit.TextUnit = 13.sp) =
    Text(t, color = c, fontSize = size, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())

@Composable private fun Card2(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.Panel).padding(16.dp), content = content)

@Composable private fun Banner(text: String, color: Color) =
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = .14f)).padding(12.dp)) {
        Text(text, color = color, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
    }

@Composable
private fun ScoreCard(snap: Snapshot?) {
    val accent = T.hex(snap?.colorHex ?: "#8A97A8")
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.Panel).padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        /* Ring und Schrift richten sich nach der verfügbaren Breite. Die Ringgröße wächst nur
           begrenzt mit der Systemschrift; die Zahl wird so klein, dass sie im Ring bleibt, und
           die Textzeilen brechen innerhalb des Rings um, statt über ihn hinaus zu laufen.
           Wächst der Text dennoch in die Höhe, zieht die Fläche mit (defaultMinSize statt fester Höhe). */
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val fontScale = LocalDensity.current.fontScale
            val base = (maxWidth * 0.64f).coerceIn(160.dp, 240.dp)
            val ring = minOf(base * (fontScale / 1.3f).coerceIn(1f, 1.5f), maxWidth * 0.92f)
            /* ALLE Schriften im Ring hängen am Ringdurchmesser, nicht direkt an der Systemschrift:
               in dp gerechnet und durch die Schriftskala geteilt. Der Ring wächst mit der Skala
               (begrenzt), der Text wächst im selben Verhältnis mit und bleibt deshalb bei jeder
               Skala im Kreis. Am Gerät gesehen (Skala 1,5, 375 dp Breite): mit festen sp-Größen
               brach „Zustandsscore / 100" um und die Belastungszeile lief in den Ring. */
            fun ringSp(share: Float) = (ring.value * share / fontScale).sp
            val numberSp = ringSp(0.30f)
            Box(Modifier.width(ring).defaultMinSize(minHeight = ring), contentAlignment = Alignment.Center) {
                val pct = (snap?.score ?: 0) / 100f
                Canvas(Modifier.matchParentSize()) {
                    // in dp, nicht in Pixeln: sonst ist der Ring je nach Displaydichte unterschiedlich dick
                    val stroke = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round)
                    val d = minOf(size.width, size.height)
                    val inset = stroke.width / 2f
                    val arc = Size(d - stroke.width, d - stroke.width)
                    val tl = Offset((size.width - d) / 2f + inset, (size.height - d) / 2f + inset)
                    drawArc(T.Line, -90f, 360f, false, topLeft = tl, size = arc, style = stroke)
                    drawArc(accent, -90f, 360f * pct, false, topLeft = tl, size = arc, style = stroke)
                }
                Column(Modifier.widthIn(max = ring * 0.80f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(snap?.score?.toString() ?: "–", color = T.Text, fontSize = numberSp,
                        fontWeight = FontWeight.Bold, maxLines = 1)
                    Text("Zustandsscore / 100", color = T.Muted, fontSize = ringSp(0.060f), textAlign = TextAlign.Center,
                        maxLines = 1, softWrap = false)
                    Text(snap?.word ?: "", color = accent, fontSize = ringSp(0.066f), fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    // Die Zahl ist der Basiswert; die Belastung wird nur genannt, wenn sie wirkt
                    snap?.takeIf { it.deduction > 0 }?.let {
                        Text("Belastung −${it.deduction}", color = T.Amber, fontSize = ringSp(0.060f),
                            fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        snap?.let {
            Spacer(Modifier.height(14.dp))
            it.scoreContext?.let { ctx ->
                Text(ctx, color = T.Text, fontSize = 11.5.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(6.dp))
            }
            Text("Stand ${standPhrase(it.updatedAt, LocalDate.now())}",
                color = T.Muted, fontSize = 11.sp, textAlign = TextAlign.Center)
            Text((if (it.renormalized) "Teilweise fehlende Daten — Gewichte neu normiert · " else "") + "Datenstand ${dayFull(it.dataDate)}",
                color = T.Muted, fontSize = 11.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(14.dp))
            OutlinedButton(
                onClick = { open = !open },
                border = BorderStroke(1.dp, T.Line),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = T.Text),
            ) {
                Text(if (open) "Zusammensetzung verbergen ▴" else "Zusammensetzung anzeigen ▾", fontSize = 13.sp,
                    textAlign = TextAlign.Center)
            }
            if (open) Column(Modifier.fillMaxWidth()) {
                Spacer(Modifier.height(8.dp))
                it.components.forEach { c -> ComponentRow(c) }
                Text("Basiswert ${it.baseScore ?: "–"} aus den Messwerten" +
                    (if (it.deduction > 0) " · Belastung −${it.deduction} aus dem Trainingsverlauf" else ""),
                    color = T.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                if (it.limits.isNotEmpty()) Text("Limitierende Faktoren: " + it.limits.joinToString("; "),
                    color = T.Amber, fontSize = 11.5.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

@Composable
private fun ComponentRow(c: Snapshot.Component) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // Ohne Wert trägt die Komponente nichts bei: ihr Nenngewicht anzuzeigen, widerspräche den neu normierten anderen
            Text(if (c.sub != null) "${c.name} · ${c.weightPct} %" else "${c.name} · nicht bewertet", color = T.Text, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(c.sub?.let { "$it/100" } ?: "–", color = T.hex(c.colorHex), fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Text(c.explanation, color = T.Muted, fontSize = 12.sp)
        val frac = ((c.sub ?: 0).coerceIn(0, 100)) / 100f
        Box(Modifier.fillMaxWidth().height(5.dp).padding(top = 3.dp).clip(RoundedCornerShape(3.dp)).background(T.Line)) {
            Box(Modifier.fillMaxWidth(frac).height(5.dp).clip(RoundedCornerShape(3.dp)).background(T.hex(c.colorHex)))
        }
    }
}

@Composable
private fun RecoCard(snap: Snapshot) {
    val accent = T.hex(snap.colorHex)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.Panel).padding(14.dp)) {
        Box(Modifier.size(14.dp).clip(RoundedCornerShape(7.dp)).background(accent))
        Column(Modifier.padding(start = 12.dp)) {
            Text(snap.recoTitle, color = T.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(snap.recoText, color = T.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** Geplante Einheit aus dem intervals.icu-Kalender mit Bewertung; die App ändert den Kalender nicht. */
@Composable
private fun PlanCard(plan: Snapshot.Plan?, tomorrow: String?) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.Panel).padding(14.dp)) {
        if (plan != null) {
            val c = T.hex(plan.colorHex)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Heute geplant", color = T.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                Box(Modifier.clip(RoundedCornerShape(10.dp)).background(c.copy(alpha = .16f)).padding(horizontal = 9.dp, vertical = 3.dp)) {
                    Text(plan.fitLabel, color = c, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Text(plan.name, color = T.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
            Text("${plan.kind} · ${plan.summary}", color = T.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 1.dp))
            Text(plan.text, color = T.Text, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        }
        if (tomorrow != null) Text(tomorrow, color = T.Muted, fontSize = 12.sp,
            modifier = Modifier.padding(top = if (plan != null) 8.dp else 0.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThresholdChips(t: Snapshot.Thresholds) {
    val items = buildList {
        t.outdoorFtp?.let { ftp ->
            add("FTP outdoor $ftp W" + (t.ftpPerKg?.let { " · ${String.format(Locale.GERMANY, "%.2f", it)} W/kg" } ?: ""))
        }
        t.indoorFtp?.let { add("FTP indoor $it W") }
        t.eftp?.let { add("eFTP $it W") }
        t.lthr?.let { add("LTHR $it") }
        t.maxHr?.let { add("HF max $it") }
    }
    if (items.isEmpty()) return
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach {
            Text(it, color = T.Text, fontSize = 11.sp,
                modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(T.Chip)
                    .padding(horizontal = 10.dp, vertical = 5.dp))
        }
    }
}

@Composable
private fun TileGrid(tiles: List<Snapshot.Tile>, vo2max: Snapshot.Vo2max?, onVo2max: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        tiles.chunked(2).forEach { row ->
            // Beide Kacheln einer Zeile gleich hoch: die Zeile misst die höhere Kachel, die andere streckt sich
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { t ->
                    Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(16.dp)).background(T.Panel).padding(12.dp)) {
                        Text(t.label.uppercase(), color = T.Muted, fontSize = 11.sp)
                        Text(t.value, color = T.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Text(t.sub, color = T.Muted, fontSize = 11.sp)
                    }
                }
                // Bei ungerader Zahl füllt die VO2max-Kachel die Lücke …
                if (row.size == 1) {
                    if (vo2max != null) Vo2maxTile(vo2max, Modifier.weight(1f).fillMaxHeight(), onVo2max)
                    else Spacer(Modifier.weight(1f))
                }
            }
        }
        // … sonst bekommt sie eine eigene Zeile über die ganze Breite
        if (vo2max != null && tiles.size % 2 == 0) Vo2maxTile(vo2max, Modifier.fillMaxWidth(), onVo2max)
    }
}
