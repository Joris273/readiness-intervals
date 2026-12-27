package com.readiness.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.readiness.app.data.Snapshot
import com.readiness.app.data.dayFull
import java.util.Locale

/** Kachel der Übersicht: aufgebaut wie die übrigen, Antippen öffnet den Verlauf. */
@Composable
fun Vo2maxTile(v: Snapshot.Vo2max, modifier: Modifier, onOpen: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(T.Panel)
        .clickable(onClickLabel = "Verlauf der VO2max öffnen", onClick = onOpen).padding(12.dp)) {
        Text(v.tile.label.uppercase(Locale.GERMANY), color = T.Muted, fontSize = 11.sp)
        Text(v.tile.value, color = T.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Text(v.tile.sub, color = T.Muted, fontSize = 11.sp)
        Text("Verlauf ansehen ▸", color = T.Text, fontSize = 11.5.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

/**
 * Detailansicht über der Übersicht: Stand, Verlauf der letzten zwölf Monate und jede Fahrt mit ihrer
 * Güte oder dem Grund, warum sie nicht zählt. Eigene Ansicht statt einer weiteren Karte, damit die
 * Übersicht bis auf die Kachel unverändert bleibt.
 */
@Composable
fun Vo2maxScreen(v: Snapshot.Vo2max, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    LazyColumn(Modifier.fillMaxSize().background(T.Bg).windowInsetsPadding(WindowInsets.safeDrawing),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück zur Übersicht", tint = T.Text) }
                Text(v.tile.label, color = T.Text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp))
            }
        }
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.Panel).padding(16.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(v.tile.value, color = T.Text, fontSize = 40.sp, fontWeight = FontWeight.Bold)
                    if (v.unit.isNotEmpty()) Text(v.unit, color = T.Muted, fontSize = 14.sp,
                        modifier = Modifier.padding(start = 8.dp, bottom = 7.dp))
                }
                v.lines.forEachIndexed { i, line ->
                    Text(line, color = if (i == 0) T.Text else T.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        if (v.levels.size >= 2) item {
            Spacer(Modifier.height(12.dp))
            Vo2maxChart(v)
        }
        item {
            Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(16.dp)).background(T.Panel).padding(16.dp)) {
                Text("So entsteht der Wert", color = T.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(HOW, color = T.Muted, fontSize = 12.5.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        if (v.rides.isNotEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().padding(top = 12.dp)
                    .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(T.Panel)
                    .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp)) {
                    Text("Fahrten", color = T.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(v.ridesNote, color = T.Muted, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                }
            }
            itemsIndexed(v.rides) { i, r ->
                val last = i == v.rides.lastIndex
                val shape = if (last) RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp) else RoundedCornerShape(0.dp)
                Column(Modifier.fillMaxWidth().clip(shape).background(T.Panel).padding(horizontal = 16.dp)) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(T.Line))
                    RideRow(r)
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

/** Datum links, Einzelwert und Güte rechts; nicht gewertete Fahrten nennen stattdessen den Grund. */
@Composable
private fun RideRow(r: Snapshot.Vo2maxRide) {
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(dayFull(r.date), color = T.Text, fontSize = 13.sp, modifier = Modifier.width(92.dp))
        if (r.value != null) {
            Text("Güte ${r.quality}", color = T.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text(String.format(Locale.GERMANY, "%.1f", r.value), color = T.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        } else Text("nicht gewertet: ${r.note}", color = T.Faint, fontSize = 12.sp, modifier = Modifier.weight(1f))
    }
}

private const val HOW =
    "Aus Leistung, Herzfrequenz und Gewicht: In gleichmäßigen Abschnitten ab 70 % der HFmax wird die " +
    "Sauerstoffaufnahme berechnet und bis zur HFmax verlängert. Eine einzelne Fahrt streut um rund ±3 " +
    "(Tagesform, Hitze, Koffein). Deshalb zählt der gemittelte Stand, in dem ältere Fahrten nach und nach an " +
    "Gewicht verlieren.\n\n" +
    "Geeicht ist die Schätzung am Rechenverfahren von Garmin/Firstbeat, gerechnet wird mit HFmax und Gewicht aus " +
    "intervals.icu. Frühere Garmin-Werte können abweichen, wenn dort eine andere HFmax hinterlegt war: 5 Schläge " +
    "machen rund 2 aus. Es bleibt eine Schätzung, kein Laborwert, und sie geht nicht in den Zustandsscore ein.\n\n" +
    "Weil die HFmax so viel ausmacht, vergleicht die App sie mit dem höchsten Puls der letzten 12 Monate. Fahrten ohne " +
    "Leistungsdaten lässt sie dabei weg, denn dort misst oft die Uhr am Handgelenk. Änderst du die HFmax in " +
    "intervals.icu, gilt der neue Wert für den ganzen Verlauf."
