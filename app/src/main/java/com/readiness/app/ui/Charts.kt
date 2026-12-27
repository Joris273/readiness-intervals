package com.readiness.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.readiness.app.data.Snapshot
import com.readiness.app.data.dayFull
import com.readiness.app.data.dayShort
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Verlaufsdiagramme mit Achsenbeschriftung und antippbaren Datenpunkten.
 *
 * Bewusst ohne Diagramm-Bibliothek: die Darstellungen sind einfach genug, und eine
 * zusätzliche Abhängigkeit brächte Versionsrisiko in den Build.
 *
 * Die Werte stehen als Ableseleiste ÜBER dem Diagramm, nicht als schwebende Sprechblase.
 * Auf einem Telefon verdeckt eine Blase genau die Stelle, die man betrachtet, und der
 * Finger liegt ohnehin darauf.
 */

/** Achsenbeschriftung: auf dichten Displays war 9,5 sp kaum lesbar (ca. 1,4 mm Schrifthöhe). */
private val AXIS_SP = 11.sp

/** Höhe der Zeichenfläche. Die Y-Achse hat keine eigene Breite mehr, sie richtet sich nach ihrem Text. */
private val PLOT_H = 140.dp

private data class Scale(val min: Double, val max: Double) {
    val span get() = (max - min).takeIf { it > 1e-9 } ?: 1.0
    fun y(v: Double, h: Float) = h - ((v - min) / span * h).toFloat()
}

private fun scaleOf(values: List<Double?>, pad: Double = 0.1, forceZero: Boolean = false): Scale {
    val vs = values.filterNotNull()
    if (vs.isEmpty()) return Scale(0.0, 1.0)
    var lo = vs.min(); var hi = vs.max()
    if (forceZero) lo = minOf(lo, 0.0)
    val p = (hi - lo).takeIf { it > 1e-9 }?.times(pad) ?: 1.0
    return Scale(lo - p, hi + p)
}

/* Strichstärken und Punktgrößen in dp: in Pixeln angegeben wären sie auf einem dichten Display
   nur halb so kräftig wie auf einem groben. */
private fun DrawScope.polyline(values: List<Double?>, s: Scale, color: Color, width: Dp) {
    if (values.count { it != null } < 2) return
    val stepX = size.width / (values.size - 1).coerceAtLeast(1)
    val path = Path(); var started = false
    values.forEachIndexed { i, v ->
        if (v == null) { started = false; return@forEachIndexed }
        val x = i * stepX; val y = s.y(v, size.height)
        if (!started) { path.moveTo(x, y); started = true } else path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(width = width.toPx(), cap = StrokeCap.Round))
}

private fun DrawScope.marker(index: Int, count: Int, color: Color) {
    val stepX = size.width / (count - 1).coerceAtLeast(1)
    val x = index * stepX
    drawLine(color.copy(alpha = .55f), Offset(x, 0f), Offset(x, size.height), strokeWidth = 0.75.dp.toPx())
}

private fun DrawScope.dot(index: Int, count: Int, v: Double?, s: Scale, color: Color) {
    if (v == null) return
    val stepX = size.width / (count - 1).coerceAtLeast(1)
    drawCircle(color, radius = 2.dp.toPx(), center = Offset(index * stepX, s.y(v, size.height)))
}

/* Dezimalkomma immer deutsch, unabhängig von der Systemsprache des Geräts. */
private fun fmt(v: Double?, d: Int = 0) =
    if (v == null) "–" else String.format(Locale.GERMANY, "%.${d}f", v)

/* „TT.MM.“ — im deutschen Sprachraum üblich; vorher Monat.Tag („09.29“). */
private fun dayLabel(date: String) = dayShort(date)

/** Gemeinsames Gerüst: Titel, Legende, Ableseleiste, Y-Achse, Zeichenfläche, X-Achse. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChartFrame(
    title: String,
    legend: List<Pair<String, Color>>,
    readout: String,
    yLabels: List<String>,
    xLabels: List<String>,
    /* Schlüssel der Gesten: ändert er sich (z. B. neue Punktzahl), werden die Eingabeblöcke
       neu gebunden. Ohne ihn hielten sie die Auswahl der alten Punkte fest. */
    key: Int,
    onPick: (Float, Float) -> Unit,
    draw: DrawScope.() -> Unit,
) {
    /* Immer der aktuelle Auswahlcode: die Gesten-Blöcke unten sind auf den Schlüssel geschlüsselt
       und würden sonst eine veraltete Funktion (mit alten Punkten) festhalten. */
    val pick by rememberUpdatedState(onPick)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.Panel).padding(14.dp)) {
        Text(title, color = T.Text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        // Die Legende darf bei großer Schrift umbrechen, statt abgeschnitten zu werden
        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            legend.forEach { (label, c) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(c))
                    Text(" $label", color = T.Muted, fontSize = 11.sp)
                }
            }
        }
        Text(readout, color = T.Text, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))

        Row(Modifier.fillMaxWidth()) {
            // Y-Achse: drei Marken, oben nach unten. Ihre Breite richtet sich nach dem Text
            // (keine feste Spalte), einzeilig, ohne Umbruch innerhalb einer Zahl.
            Column(Modifier.height(PLOT_H), verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End) {
                yLabels.forEach { Text(it, color = T.Faint, fontSize = AXIS_SP, maxLines = 1, softWrap = false) }
            }
            Column(Modifier.weight(1f).padding(start = 6.dp)) {
                /* Nur HORIZONTALES Ziehen gehört dem Diagramm. Ein vertikales Wischen darüber
                   bleibt beim Scrollen der Seite (und beim Ziehen zum Aktualisieren). */
                Canvas(Modifier.fillMaxWidth().height(PLOT_H)
                    .pointerInput(key) { detectTapGestures { pick(it.x, size.width.toFloat()) } }
                    .pointerInput(key) {
                        detectHorizontalDragGestures { change, _ -> pick(change.position.x, size.width.toFloat()) }
                    }
                ) { draw() }
                // X-Achse liegt unter der Zeichenfläche und fluchtet damit automatisch
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    xLabels.forEach { Text(it, color = T.Faint, fontSize = AXIS_SP, maxLines = 1, softWrap = false) }
                }
            }
        }
    }
}

/** Form (TSB) und HRV. Zwei Größen mit unterschiedlichen Einheiten, jeweils eigene Skala. */
@Composable
fun TsbHrvChart(points: List<Snapshot.ChartPoint>) {
    if (points.size < 2) return
    var sel by remember(points.size) { mutableStateOf(points.lastIndex) }
    val tsb = points.map { it.tsb }
    val hrv = points.map { it.hrv }
    val sT = scaleOf(tsb, forceZero = true)
    val sH = scaleOf(hrv, pad = 0.2)
    val cT = T.hex("#A78BFA"); val cH = T.hex("#4CC3FF")
    val p = points[sel]

    ChartFrame(
        title = "Form (TSB) und HRV · 30 Tage",
        legend = listOf("TSB zu Tagesbeginn" to cT, "HRV (ms)" to cH),
        readout = "${dayLabel(p.date)} · TSB ${fmt(p.tsb, 1)} · HRV ${fmt(p.hrv, 0)} ms",
        yLabels = listOf(fmt(sT.max, 0), fmt((sT.min + sT.max) / 2, 0), fmt(sT.min, 0)),
        xLabels = listOf(dayLabel(points.first().date),
            dayLabel(points[points.size / 2].date), dayLabel(points.last().date)),
        key = points.size,
        onPick = { x, w -> sel = ((x / w) * (points.size - 1)).roundToInt().coerceIn(0, points.lastIndex) },
    ) {
        // Nulllinie der TSB-Skala als Orientierung
        if (sT.min <= 0 && sT.max >= 0)
            drawLine(T.Line, Offset(0f, sT.y(0.0, size.height)), Offset(size.width, sT.y(0.0, size.height)), 0.5.dp.toPx())
        marker(sel, points.size, T.Muted)
        polyline(hrv, sH, cH, 1.dp)
        polyline(tsb, sT, cT, 1.25.dp)
        dot(sel, points.size, points[sel].hrv, sH, cH)
        dot(sel, points.size, points[sel].tsb, sT, cT)
    }
}

/** Fitness (CTL), Ermüdung (ATL) und die Tagesbelastung als Balken. */
@Composable
fun LoadChart(points: List<Snapshot.ChartPoint>) {
    if (points.size < 2) return
    var sel by remember(points.size) { mutableStateOf(points.lastIndex) }
    val ctl = points.map { it.ctl }
    val atl = points.map { it.atl }
    val loads = points.map { it.load }
    val hi = maxOf(ctl.filterNotNull().maxOrNull() ?: 0.0, atl.filterNotNull().maxOrNull() ?: 0.0,
        loads.maxOrNull() ?: 0.0, 1.0) * 1.1
    val s = Scale(0.0, hi)
    val cBar = T.hex("#5B6C85")
    val p = points[sel]

    ChartFrame(
        title = "Fitness, Ermüdung und Tagesbelastung · 30 Tage",
        legend = listOf("CTL" to T.Green, "ATL" to T.Amber, "Belastung" to cBar),
        // Tagesendwerte; die Form zu Tagesbeginn zeigt die Grafik darüber
        readout = "${dayLabel(p.date)} · CTL ${fmt(p.ctl, 0)} · ATL ${fmt(p.atl, 0)} · Belastung ${fmt(p.load, 0)}",
        yLabels = listOf(fmt(hi, 0), fmt(hi / 2, 0), "0"),
        xLabels = listOf(dayLabel(points.first().date),
            dayLabel(points[points.size / 2].date), dayLabel(points.last().date)),
        key = points.size,
        onPick = { x, w -> sel = ((x / w) * (points.size - 1)).roundToInt().coerceIn(0, points.lastIndex) },
    ) {
        val stepX = size.width / (points.size - 1).coerceAtLeast(1)
        val barW = (stepX * 0.55f).coerceAtLeast(1.dp.toPx())
        loads.forEachIndexed { i, l ->
            if (l <= 0) return@forEachIndexed
            val h = (l / s.span * size.height).toFloat()
            drawRect(if (i == sel) cBar.copy(alpha = 1f) else cBar.copy(alpha = .75f),
                Offset(i * stepX - barW / 2, size.height - h), Size(barW, h))
        }
        marker(sel, points.size, T.Muted)
        polyline(atl, s, T.Amber, 1.dp)
        polyline(ctl, s, T.Green, 1.25.dp)
        dot(sel, points.size, points[sel].atl, s, T.Amber)
        dot(sel, points.size, points[sel].ctl, s, T.Green)
    }
}

/** Ein Kalendertag der VO2max-Reihe: der an diesem Tag gezeigte Stand und die Fahrten des Tages. */
private class Vo2maxDay(val date: LocalDate, val level: Double?, val rides: List<Snapshot.Vo2maxRide>)

private val MONTH_YEAR = DateTimeFormatter.ofPattern("MMM yy", Locale.GERMANY)

/**
 * Rad-VO2max der letzten zwölf Monate: der Stand als Linie, die einzelnen Fahrten als Punkte.
 *
 * Die Linie ist die Aussage. Sie hält zwischen zwei Fahrten den letzten Stand — genau das, was die
 * Kachel an diesem Tag gezeigt hätte. Fahrten mit wenig nutzbarer Zeit erscheinen blasser, sie zählen
 * auch weniger. Die Zeitachse reicht bis heute, damit ein gealterter Stand als solcher erkennbar ist.
 */
@Composable
fun Vo2maxChart(v: Snapshot.Vo2max) {
    val days = remember(v) {
        val levels = v.levels.associate { it.date to it.value }          // mehrere Fahrten am Tag: der letzte Stand gilt
        val rides = v.rides.groupBy { it.date }
        val start = LocalDate.parse(minOf(v.levels.first().date, v.rides.filter { it.value != null }.minOfOrNull { it.date } ?: v.levels.first().date))
        val end = maxOf(LocalDate.now(), LocalDate.parse(v.levels.last().date))
        var level: Double? = null
        generateSequence(start) { d -> d.plusDays(1).takeIf { !it.isAfter(end) } }.map { d ->
            level = levels[d.toString()] ?: level
            Vo2maxDay(d, level, rides[d.toString()].orEmpty())
        }.toList()
    }
    if (days.size < 2) return
    var sel by remember(days.size) { mutableStateOf(days.lastIndex) }
    val line = days.map { it.level }
    val s = scaleOf(line + days.flatMap { d -> d.rides.map { it.value } }, pad = 0.05)
    val cLine = T.hex("#4CC3FF"); val cDot = T.Muted
    val p = days[sel]
    val rideText = when {
        p.rides.isEmpty() -> "keine Fahrt"
        else -> p.rides.joinToString(", ") { r -> r.value?.let { "Fahrt ${fmt(it, 1)} (${r.quality})" } ?: "Fahrt nicht gewertet" }
    }

    ChartFrame(
        title = "Verlauf",
        legend = listOf("Stand" to cLine, "Fahrt" to cDot, "Fahrt mit wenig nutzbarer Zeit" to cDot.copy(alpha = .4f)),
        readout = "${dayFull(p.date.toString())} · Stand ${fmt(p.level, 1)} · $rideText",
        yLabels = listOf(fmt(s.max, 0), fmt((s.min + s.max) / 2, 0), fmt(s.min, 0)),
        xLabels = listOf(days.first(), days[days.size / 2], days.last()).map { it.date.format(MONTH_YEAR) },
        key = days.size,
        onPick = { x, w -> sel = ((x / w) * (days.size - 1)).roundToInt().coerceIn(0, days.lastIndex) },
    ) {
        marker(sel, days.size, T.Muted)
        val stepX = size.width / (days.size - 1)
        days.forEachIndexed { i, d ->
            d.rides.forEach { r ->
                // je weniger nutzbare Zeit, desto blasser
                val alpha = when (r.quality) { "gut" -> .8f; "mittel" -> .55f; else -> .35f }
                if (r.value != null) drawCircle(cDot.copy(alpha = alpha), radius = 1.5.dp.toPx(), center = Offset(i * stepX, s.y(r.value, size.height)))
            }
        }
        polyline(line, s, cLine, 2.dp)
        dot(sel, days.size, p.level, s, cLine)
    }
}

/**
 * Körpergewicht: einzelne Wiegetage als Punkte, das 7-Tage-Mittel als Linie.
 *
 * Die Linie ist die Aussage, die Punkte sind das Rauschen darum — ein einzelner Wert schwankt
 * mit Flüssigkeit und Glykogen leicht um ein halbes Kilo. Nicht gewogene Tage bleiben leer,
 * statt mit dem Vortageswert aufgefüllt zu werden.
 */
@Composable
fun WeightChart(points: List<Snapshot.WeightPoint>) {
    if (points.size < 2) return
    var sel by remember(points.size) { mutableStateOf(points.lastIndex) }
    val kg = points.map { it.kg }
    val mean = points.map { it.mean7 }
    val s = scaleOf(kg + mean, pad = 0.15)
    val cDot = T.hex("#8A97A8"); val cLine = T.hex("#F472B6")
    val p = points[sel]

    ChartFrame(
        title = "Gewicht · ${points.size} Tage",
        legend = listOf("gewogen" to cDot, "7-Tage-Mittel" to cLine),
        readout = "${dayLabel(p.date)} · " + (p.kg?.let { "${fmt(it, 1)} kg" } ?: "nicht gewogen") +
            (p.mean7?.let { " · 7-T-Mittel ${fmt(it, 1)} kg" } ?: ""),
        yLabels = listOf(fmt(s.max, 1), fmt((s.min + s.max) / 2, 1), fmt(s.min, 1)),
        xLabels = listOf(dayLabel(points.first().date),
            dayLabel(points[points.size / 2].date), dayLabel(points.last().date)),
        key = points.size,
        onPick = { x, w -> sel = ((x / w) * (points.size - 1)).roundToInt().coerceIn(0, points.lastIndex) },
    ) {
        marker(sel, points.size, T.Muted)
        val stepX = size.width / (points.size - 1).coerceAtLeast(1)
        kg.forEachIndexed { i, v ->
            if (v != null) drawCircle(cDot.copy(alpha = .7f), radius = 1.5.dp.toPx(), center = Offset(i * stepX, s.y(v, size.height)))
        }
        polyline(mean, s, cLine, 1.25.dp)
        dot(sel, points.size, points[sel].mean7, s, cLine)
        dot(sel, points.size, points[sel].kg, s, T.Text)
    }
}
