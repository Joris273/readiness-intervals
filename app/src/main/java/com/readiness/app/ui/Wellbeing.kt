package com.readiness.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.readiness.app.data.Snapshot

/**
 * Befinden: die Abfrage (sechs Fragen, je vier Stufen wie in intervals.icu: 1 = bestens … 4 = schlecht)
 * und der Verlauf der letzten 28 Tage mit Auffälligkeiten.
 */
private data class Question(val title: String, val options: List<String>)

private val QUESTIONS = listOf(
    Question("Müdigkeit", listOf("frisch", "normal", "müde", "erschöpft")),
    Question("Muskelkater / Beine", listOf("keiner", "leicht", "deutlich", "stark")),
    Question("Stress", listOf("kaum", "normal", "hoch", "sehr hoch")),
    Question("Stimmung", listOf("sehr gut", "gut", "mäßig", "schlecht")),
    Question("Motivation", listOf("sehr hoch", "hoch", "mittel", "gering")),
    Question("Beschwerden / Verletzung", listOf("keine", "leicht", "deutlich", "verletzt")),
)

/** Farbe je Stufe: 1 gut … 4 schlecht; kein Eintrag = Linie. */
private fun levelColor(v: Int?): Color = when (v) {
    1 -> T.Green
    2 -> Color(0xFF8FD694)
    3 -> T.Amber
    4 -> T.Red
    else -> T.Line
}

/** Aufforderung oben in der App, solange heute nichts eingetragen ist. */
@Composable
fun WellbeingPrompt(pending: Boolean, onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.Panel).padding(14.dp)) {
        Text("Wie fühlst du dich heute?", color = T.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Sechs kurze Fragen — sie fließen in Score und Verlauf ein und gehen an intervals.icu.",
            color = T.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
        Button(onOpen, modifier = Modifier.padding(top = 8.dp)) { Text("Befinden eintragen") }
        if (pending) Text("Letzter Eintrag noch nicht übertragen — wird beim nächsten Laden nachgesendet.",
            color = T.Amber, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

/** Oben in der App, sobald der Verlauf etwas Auffälliges zeigt — der wichtigste Befund zuerst. */
@Composable
fun WellbeingAlert(findings: List<String>) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(T.Amber.copy(alpha = .12f)).padding(12.dp)) {
        Text("Auffällig im Befinden", color = T.Amber, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
        Text(findings.first(), color = T.Text, fontSize = 12.5.sp, modifier = Modifier.padding(top = 2.dp))
        if (findings.size > 1) Text("Weitere ${findings.size - 1} im Befindens-Verlauf weiter unten.",
            color = T.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
fun WellbeingDialog(initial: List<Int?>, onDismiss: () -> Unit, onSave: (List<Int>) -> Unit) {
    // 0 = noch nicht gewählt; Beschwerden starten bei „keine“, damit sie keinen zusätzlichen Tipp kosten
    val sel = rememberSaveable(saver = listSaver<SnapshotStateList<Int>, Int>(
        save = { it.toList() }, restore = { mutableStateListOf(*it.toTypedArray()) })) {
        mutableStateListOf(*List(6) { i -> initial.getOrNull(i) ?: if (i == 5) 1 else 0 }.toTypedArray())
    }
    val complete = sel.all { it in 1..4 }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { Button(enabled = complete, onClick = { onSave(sel.toList()) }) { Text("Speichern") } },
        dismissButton = { TextButton(onDismiss) { Text("Abbrechen") } },
        title = { Text("Befinden heute") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Aus dem Bauch heraus: wie es dir JETZT geht, nicht wie es gestern war.",
                    color = T.Muted, fontSize = 11.5.sp)
                QUESTIONS.forEachIndexed { qi, q ->
                    Text(q.title.uppercase(), color = T.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        q.options.forEachIndexed { oi, label ->
                            val v = oi + 1
                            val on = sel[qi] == v
                            Box(
                                Modifier.weight(1f).defaultMinSize(minHeight = 44.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (on) levelColor(v) else T.Chip)
                                    .clickable { sel[qi] = v }
                                    .padding(horizontal = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(label, color = if (on) T.Bg else T.Text, fontSize = 12.sp, textAlign = TextAlign.Center,
                                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 2)
                            }
                        }
                    }
                }
            }
        })
}

/** Verlauf: Auffälligkeiten oben, darunter je Frage die letzten 28 Tage als Kästchen. */
@Composable
fun WellbeingHistoryCard(w: Snapshot.Wellbeing, pending: Boolean, onEdit: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.Panel).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Befinden · 28 Tage", color = T.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("${w.entries28} von 28 Tagen eingetragen", color = T.Muted, fontSize = 11.sp)
            }
            TextButton(onEdit) { Text(if (w.entered) "Heute ändern" else "Eintragen", fontSize = 13.sp) }
        }
        if (pending) Text("Heutiger Eintrag noch nicht an intervals.icu übertragen — wird nachgesendet.",
            color = T.Amber, fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        if (w.findings.isEmpty())
            Text(if (w.entries28 >= 7) "Keine Auffälligkeiten im Verlauf." else
                "Auffälligkeiten erkennt die App nach etwa einer Woche mit Einträgen, den Vergleich mit deinem Üblichen nach rund drei Wochen.",
                color = T.Muted, fontSize = 12.sp)
        else w.findings.forEach { f ->
            Row(Modifier.padding(vertical = 3.dp)) {
                Box(Modifier.padding(top = 5.dp).size(7.dp).clip(RoundedCornerShape(4.dp)).background(T.Amber))
                Text(f, color = T.Text, fontSize = 12.5.sp, modifier = Modifier.padding(start = 8.dp))
            }
        }
        Spacer(Modifier.height(10.dp))
        w.rows.forEach { r ->
            Column(Modifier.padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(r.label, color = T.Text, fontSize = 12.sp, modifier = Modifier.width(92.dp), maxLines = 1)
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        r.cells.forEach { v ->
                            Box(Modifier.weight(1f).height(14.dp).clip(RoundedCornerShape(2.dp)).background(levelColor(v)))
                        }
                    }
                }
                Text(r.summary, color = T.Muted, fontSize = 11.sp, modifier = Modifier.padding(start = 92.dp, top = 1.dp))
            }
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("vor 4 Wochen", color = T.Faint, fontSize = 11.sp, modifier = Modifier.padding(start = 92.dp).weight(1f))
            listOf(1, 2, 3, 4).forEach { v ->
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(levelColor(v)))
                Spacer(Modifier.width(3.dp))
            }
            Text("gut → schlecht · heute", color = T.Faint, fontSize = 11.sp, modifier = Modifier.padding(start = 4.dp))
        }
    }
}
