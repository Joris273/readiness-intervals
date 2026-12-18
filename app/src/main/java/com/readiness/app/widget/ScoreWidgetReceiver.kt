package com.readiness.app.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.updateAll

class ScoreWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ScoreWidget()
}

object WidgetUpdater {
    /** Beide Widget-Varianten gemeinsam aktualisieren. */
    suspend fun update(context: Context) {
        runCatching { ScoreWidget().updateAll(context) }
        runCatching { ScoreMiniWidget().updateAll(context) }
    }
}

/**
 * Schriftgröße der Score-Zahl aus der verfügbaren Fläche.
 *
 * Feste Größen passten nur für zweistellige Werte: „100" braucht bei fetter Schrift rund das
 * 1,9-Fache der Schriftgröße an Breite — 40 sp im 1×1-Feld waren dafür zu viel, und mit
 * vergrößerter Systemschrift wurde schon „87" knapp. Widgets kennen keine automatische
 * Textanpassung, deshalb wird hier gerechnet: Ziffernbreite und Zeilenhöhe als Anteil der
 * Schriftgröße, etwas Rand, und die Systemschriftskala herausgeteilt (sp wächst mit ihr, die
 * Fläche nicht).
 */
object WidgetText {
    /** Breite einer fetten Ziffer je Schriftgröße (Roboto ≈ 0,58; mit Reserve). */
    private const val DIGIT_EM = 0.62f
    private const val LINE_EM = 1.25f
    /** Genutzter Anteil der Fläche — der Rest ist Rand. */
    private const val FILL = 0.84f
    private const val MIN_SP = 8f

    fun fitSp(widthDp: Float, heightDp: Float, chars: Int, fontScale: Float, maxSp: Float): Float {
        val byWidth = widthDp * FILL / (DIGIT_EM * chars.coerceAtLeast(1))
        val byHeight = heightDp * FILL / LINE_EM
        val scale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
        return (minOf(byWidth, byHeight) / scale).coerceIn(MIN_SP, maxOf(MIN_SP, maxSp))
    }
}
