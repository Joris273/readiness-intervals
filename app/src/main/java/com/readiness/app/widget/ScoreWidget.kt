package com.readiness.app.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.readiness.app.MainActivity
import com.readiness.app.data.Snapshot
import com.readiness.app.data.SnapshotStore
import com.readiness.app.data.isCurrentDay
import com.readiness.app.data.standShort
import java.time.LocalDate

/**
 * Homescreen-Widget, responsiv über drei Größen. Liest ausschließlich den gespeicherten
 * Snapshot — kein Netzwerkzugriff, damit es sofort und auch offline erscheint.
 */
class ScoreWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, MEDIUM, LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = SnapshotStore(context).load()
        provideContent { GlanceTheme { Body(snap) } }
    }

    @Composable
    private fun Body(snap: Snapshot?) {
        val size = LocalSize.current
        val accent = parse(snap?.colorHex ?: "#8A97A8")
        val root = GlanceModifier.fillMaxSize().background(Color(0xFF131A24)).cornerRadius(20.dp)
            .clickable(actionStartActivity<MainActivity>()).padding(PAD)
        /* Nach der BREITE unterscheiden: SMALL und MEDIUM sind gleich hoch. Die frühere
           Abfrage über die Höhe traf deshalb nie zu, und das schmale 2×2-Widget bekam das
           breite Layout mit rund 40 dp für den Text. */
        when {
            size.width < MEDIUM.width -> Small(snap, accent, root, size)
            size.height < LARGE.height -> Medium(snap, accent, root)
            else -> Large(snap, accent, root)
        }
    }

    @Composable private fun Small(s: Snapshot?, a: Color, root: GlanceModifier, size: DpSize) =
        Column(root, horizontalAlignment = Alignment.CenterHorizontally, verticalAlignment = Alignment.CenterVertically) {
            // Kantenlänge aus der Fläche: Innenabstand und die Zeile mit dem Wort abgezogen
            val side = minOf(size.width, size.height) - PAD * 2 - WORD_LINE
            Badge(s, a, if (side > 48.dp) side else 48.dp)
            // Veralteter Stand: statt des Wortes das Datum bzw. „gestern“
            val line = if (isStale(s)) "Stand ${standShort(s!!.updatedAt, LocalDate.now())}" else s?.word ?: "—"
            Text(line, maxLines = 1, style = TextStyle(ColorProvider(a), 12.sp, FontWeight.Medium))
        }

    /* Das mittlere Widget hat nur ~116 dp Textbreite: dort zählt nur der HRV-Wert mit kurzer
       Einordnung, der TSB fällt weg, damit die Zeile in drei Zeilen bleibt. */
    @Composable private fun Medium(s: Snapshot?, a: Color, root: GlanceModifier) =
        Row(root, verticalAlignment = Alignment.CenterVertically) {
            Badge(s, a)
            Column(GlanceModifier.padding(start = 12.dp)) {
                Text(s?.recoTitle ?: "Keine Daten", maxLines = 2,
                    style = TextStyle(ColorProvider(a), 15.sp, FontWeight.Bold))
                Text(keyLine(s, withTsb = false), maxLines = 3,
                    style = TextStyle(ColorProvider(Color(0xFF8A97A8)), 12.sp))
            }
        }

    @Composable private fun Large(s: Snapshot?, a: Color, root: GlanceModifier) =
        Column(root) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Badge(s, a)
                Column(GlanceModifier.padding(start = 12.dp)) {
                    Text(s?.recoTitle ?: "Keine Daten", maxLines = 2,
                        style = TextStyle(ColorProvider(a), 16.sp, FontWeight.Bold))
                    Text(keyLine(s), maxLines = 2, style = TextStyle(ColorProvider(Color(0xFF8A97A8)), 12.sp))
                }
            }
            Text(shortText(s), maxLines = 4, modifier = GlanceModifier.padding(top = 8.dp),
                style = TextStyle(ColorProvider(Color(0xFFC7D0DC)), 12.sp))
        }

    /** Quadratische Plakette; die Schrift richtet sich nach Kantenlänge und Stellenzahl ([WidgetText]). */
    @Composable private fun Badge(s: Snapshot?, a: Color, side: Dp = 68.dp) {
        val label = s?.score?.toString() ?: "–"
        val fontScale = LocalContext.current.resources.configuration.fontScale
        Box(GlanceModifier.size(side).background(a).cornerRadius(18.dp), contentAlignment = Alignment.Center) {
            Text(label, maxLines = 1, style = TextStyle(ColorProvider(Color(0xFF04121C)),
                WidgetText.fitSp(side.value, side.value, label.length, fontScale, 64f).sp, FontWeight.Bold))
        }
    }

    private fun keyLine(s: Snapshot?, withTsb: Boolean = true): String {
        val tsb = if (withTsb) s?.tiles?.firstOrNull { it.label.contains("TSB") }?.value?.let { "TSB $it" } else null
        val base = listOfNotNull(hrvPart(s), tsb).joinToString(" · ").ifEmpty { "Zum Aktualisieren tippen" }
        return if (isStale(s)) "Stand ${standShort(s!!.updatedAt, LocalDate.now())} · $base" else base
    }

    /**
     * HRV-Wert mit kurzer Einordnung. Die Einordnung liest sich aus dem Pfeil am Anfang des
     * HRV-Untertextes (siehe SnapshotMapper, „↑ über deinem Normalband …“); ohne Pfeil bleibt nur der Wert.
     */
    private fun hrvPart(s: Snapshot?): String? {
        val tile = s?.tiles?.firstOrNull { it.label.startsWith("HRV") } ?: return null
        val word = when (tile.sub.firstOrNull()) {
            '↑' -> "über Normalband"
            '↘' -> "knapp unter Normalband"
            '↓' -> "unter Normalband"
            '→' -> "im Normalband"
            else -> null
        }
        return listOfNotNull("HRV ${tile.value}", word).joinToString(" ")
    }
    private fun isStale(s: Snapshot?): Boolean =
        s != null && !isCurrentDay(s.updatedAt, LocalDate.now())
    private fun shortText(s: Snapshot?): String {
        val t = s?.recoText ?: "Öffne die App und aktualisiere den Score."
        return if (t.length > 180) t.take(177) + "…" else t
    }
    private fun parse(hex: String) = runCatching { Color(android.graphics.Color.parseColor(hex)) }
        .getOrDefault(Color(0xFF8A97A8))

    companion object {
        val SMALL = DpSize(120.dp, 120.dp)
        val MEDIUM = DpSize(220.dp, 120.dp)
        val LARGE = DpSize(250.dp, 200.dp)
        private val PAD = 12.dp
        /** Höhe der Textzeile unter der Plakette im schmalen Layout. */
        private val WORD_LINE = 20.dp
    }
}
