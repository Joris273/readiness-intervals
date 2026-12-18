package com.readiness.app.widget

import android.content.Context
import androidx.compose.ui.graphics.Color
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
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.fillMaxSize
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.readiness.app.MainActivity
import com.readiness.app.data.SnapshotStore
import com.readiness.app.data.isCurrentDay
import java.time.LocalDate

/**
 * Minimales Widget: nur die Zahl, vollflächig in der Ampelfarbe.
 *
 * Auf einem Feld von 1×1 ist jedes zusätzliche Zeichen verlorene Lesbarkeit. Der Score
 * beantwortet die Frage „wie fit bin ich heute?" bereits allein, die Farbe liefert die
 * Einordnung ohne ein einziges Wort. Für alles Weitere genügt ein Tippen — die App ist
 * ohnehin nur eine Berührung entfernt.
 */
class ScoreMiniWidget : GlanceAppWidget() {

    /* Exact statt Single: die Schrift richtet sich nach der TATSÄCHLICHEN Feldgröße, und die
       unterscheidet sich je Launcher und Raster deutlich (siehe [WidgetText]). */
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = SnapshotStore(context).load()
        // Veralteter Stand (nicht von heute): neutrales Grau statt Ampelfarbe, ohne Zusatztext
        val stale = snap != null && !isCurrentDay(snap.updatedAt, LocalDate.now())
        val accent = if (stale) Color(0xFF8A97A8)
            else runCatching { Color(android.graphics.Color.parseColor(snap?.colorHex ?: "#8A97A8")) }
                .getOrDefault(Color(0xFF8A97A8))
        val label = snap?.score?.toString() ?: "–"
        provideContent {
            GlanceTheme {
                val size = LocalSize.current
                val fontScale = LocalContext.current.resources.configuration.fontScale
                Box(
                    GlanceModifier.fillMaxSize().background(accent).cornerRadius(24.dp)
                        .clickable(actionStartActivity<MainActivity>()),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label, maxLines = 1,
                        style = TextStyle(ColorProvider(Color(0xFF04121C)),
                            WidgetText.fitSp(size.width.value, size.height.value, label.length, fontScale, MAX_SP).sp,
                            FontWeight.Bold),
                    )
                }
            }
        }
    }

    private companion object { const val MAX_SP = 40f }
}

class ScoreMiniWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ScoreMiniWidget()
}
