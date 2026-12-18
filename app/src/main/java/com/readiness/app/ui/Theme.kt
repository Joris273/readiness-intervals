package com.readiness.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Dunkles Material-Schema aus den `T`-Farben. Ohne dieses Schema erscheinen Dialoge,
 * Textfelder und Schaltflächen im hellen Standardschema der Bibliothek.
 */
@Composable
fun ReadinessTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = T.Green,
        onPrimary = T.Bg,
        secondary = T.Amber,
        onSecondary = T.Bg,
        tertiary = T.hex("#4CC3FF"),
        error = T.Red,
        onError = T.Bg,
        background = T.Bg,
        onBackground = T.Text,
        surface = T.Panel,
        onSurface = T.Text,
        surfaceVariant = T.Chip,
        onSurfaceVariant = T.Muted,
        surfaceContainerLowest = T.Bg,
        surfaceContainerLow = T.Panel,
        surfaceContainer = T.Panel,
        surfaceContainerHigh = T.Panel,
        surfaceContainerHighest = T.Sel,
        outline = T.Line,
        outlineVariant = T.Line,
        primaryContainer = T.Sel,
        onPrimaryContainer = T.Text,
    ), content = content)
}

object T {
    val Bg = Color(0xFF0B1017)
    val Panel = Color(0xFF131A24)
    val Line = Color(0xFF243044)
    val Text = Color(0xFFE8EDF4)
    val Muted = Color(0xFF8A97A8)
    /* Kontrast auf dem Panel ca. 4,7 : 1 (vorher 3,0 : 1); WCAG-AA für Kleinschrift */
    val Faint = Color(0xFF7A8699)
    val Chip = Color(0xFF1A2330)
    val Sel = Color(0xFF22304A)
    val Green = Color(0xFF3DDC97)
    val Amber = Color(0xFFFFC53D)
    val Red = Color(0xFFFF5C5C)

    fun hex(h: String): Color = runCatching { Color(android.graphics.Color.parseColor(h)) }.getOrDefault(Muted)
    fun deltaColor(kind: String): Color = when (kind) {
        "good" -> Green; "bad" -> Red; else -> Muted
    }
}
