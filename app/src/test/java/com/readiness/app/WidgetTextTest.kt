package com.readiness.app

import com.readiness.app.data.Snapshot
import com.readiness.app.widget.ScoreWidget
import com.readiness.app.widget.WidgetText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Method

/**
 * Score-Zahl und Widget-Texte. Die Schriftgröße wird gegen feste Sollwerte geprüft, die aus den
 * Konstanten von [WidgetText] (DIGIT_EM 0,62, LINE_EM 1,25, FILL 0,84, MIN_SP 8) von Hand
 * nachgerechnet sind — nicht gegen Werte, die der Test selbst einsetzt.
 */
class WidgetTextTest {

    /** Breite fetter Ziffern ≈ 0,58 em (Roboto): ob der gerechnete Wert in die Fläche passt. */
    private fun fits(w: Float, h: Float, chars: Int, scale: Float, max: Float): Boolean {
        val sp = WidgetText.fitSp(w, h, chars, scale, max)
        return sp * scale * 0.58f * chars <= w && sp * scale * 1.2f <= h
    }

    @Test fun dreistelligeZahlInKleinstemFeldHatFesteGroesse() {
        // 57 · 0,84 / (0,62 · 3) = 25,71 sp; die Höhe (57 · 0,84 / 1,25 = 38,3) ist nicht die Grenze
        assertEquals(25.71f, WidgetText.fitSp(57f, 57f, 3, 1f, 40f), 0.05f)
        assertTrue(fits(57f, 57f, 3, 1f, 40f))
    }

    @Test fun zweistelligeZahlWirdAufMaximumGedeckelt() {
        // Breite 70 · 0,84 / (0,62 · 2) = 47,4 sp und Höhe 60,5 sp liegen über 40 sp → Deckel
        assertEquals(40f, WidgetText.fitSp(70f, 90f, 2, 1f, 40f), 0.01f)
    }

    @Test fun passtInAllenUeblichenFlaechen() {
        for (side in listOf(57f, 64f, 68f, 76f, 96f, 120f))
            for (chars in 1..3)
                for (scale in listOf(0.85f, 1f, 1.15f, 1.3f, 2f))
                    assertTrue("$side dp, $chars Zeichen, Skala $scale", fits(side, side, chars, scale, 64f))
    }

    /** Die Systemschrift wird herausgerechnet: die Bildschirmgröße der Ziffern bleibt gleich. */
    @Test fun vergroesserteSystemschriftLaesstBildschirmgroesseGleich() {
        val normal = WidgetText.fitSp(60f, 60f, 3, 1f, 40f)
        val large = WidgetText.fitSp(60f, 60f, 3, 1.3f, 40f)
        assertEquals(normal, large * 1.3f, 0.01f)
    }

    /** Ungültige Eingaben: Untergrenze 8 sp; eine NaN-Skala zählt wie 1. */
    @Test fun unsinnigeEingabenLiefernFesteUntergrenzeUndNeutraleSkala() {
        assertEquals(8f, WidgetText.fitSp(0f, 0f, 0, 0f, 40f), 0.001f)
        assertEquals(WidgetText.fitSp(60f, 60f, 3, 1f, 40f), WidgetText.fitSp(60f, 60f, 3, Float.NaN, 40f), 0.001f)
    }

    // ------------------------------------------------------------ Textfunktionen des Widgets

    /* keyLine, hrvPart, shortText und isStale sind private Member von ScoreWidget. Sie sind reine
       Funktionen über Snapshot; aufgerufen werden sie per Reflexion, ohne Glance-Rendering. */
    private val widget = ScoreWidget()

    private fun method(name: String, vararg types: Class<*>): Method =
        ScoreWidget::class.java.getDeclaredMethod(name, *types).also { it.isAccessible = true }

    private fun hrvPart(s: Snapshot?): String? = method("hrvPart", Snapshot::class.java).invoke(widget, s) as String?
    private fun keyLine(s: Snapshot?, withTsb: Boolean): String =
        method("keyLine", Snapshot::class.java, java.lang.Boolean.TYPE).invoke(widget, s, withTsb) as String
    private fun shortText(s: Snapshot?): String = method("shortText", Snapshot::class.java).invoke(widget, s) as String
    private fun isStale(s: Snapshot?): Boolean = method("isStale", Snapshot::class.java).invoke(widget, s) as Boolean

    private fun frisch(tiles: List<Snapshot.Tile>, recoText: String = "") =
        Snapshot(tiles = tiles, recoText = recoText, updatedAt = System.currentTimeMillis())

    @Test fun hrvTeilHatEinordnungAusDemPfeil() {
        assertEquals("HRV 52 über Normalband", hrvPart(frisch(listOf(Snapshot.Tile("HRV", "52", "↑ über deinem Normalband")))))
        assertEquals("HRV 52 unter Normalband", hrvPart(frisch(listOf(Snapshot.Tile("HRV", "52", "↓ unter deinem Normalband")))))
        assertEquals("HRV 52 im Normalband", hrvPart(frisch(listOf(Snapshot.Tile("HRV", "52", "→ im Normalband")))))
        assertEquals("HRV 52 knapp unter Normalband", hrvPart(frisch(listOf(Snapshot.Tile("HRV", "52", "↘ knapp unter dem Normalband")))))
    }

    @Test fun hrvTeilOhneePfeilZeigtNurDenWert() {
        assertEquals("HRV 52", hrvPart(frisch(listOf(Snapshot.Tile("HRV", "52", "ohne Einordnung")))))
        assertNull(hrvPart(frisch(emptyList())))
        assertNull(hrvPart(null))
    }

    @Test fun schluesselzeileMitUndOhneTsb() {
        val s = frisch(listOf(Snapshot.Tile("HRV", "52", "↑ über deinem Normalband"), Snapshot.Tile("TSB", "+12", "frisch")))
        assertEquals("HRV 52 über Normalband · TSB +12", keyLine(s, withTsb = true))
        assertEquals("HRV 52 über Normalband", keyLine(s, withTsb = false))
    }

    @Test fun schluesselzeileOhneDatenFordertZumAktualisierenAuf() {
        assertEquals("Zum Aktualisieren tippen", keyLine(frisch(emptyList()), withTsb = true))
        assertEquals("Zum Aktualisieren tippen", keyLine(null, withTsb = true))
    }

    @Test fun veralteterStandWirdAusgewiesen() {
        val alt = Snapshot(tiles = listOf(Snapshot.Tile("HRV", "52", "→ im Normalband")), updatedAt = 0L)
        assertTrue(isStale(alt))
        assertTrue(keyLine(alt, withTsb = false).startsWith("Stand "))
        assertTrue(!isStale(frisch(emptyList())))
    }

    @Test fun kurzTextLaesstLangerTextGekuerzt() {
        assertEquals("Öffne die App und aktualisiere den Score.", shortText(null))
        assertEquals("Ruhig trainieren.", shortText(frisch(emptyList(), "Ruhig trainieren.")))
        val lang = shortText(frisch(emptyList(), "x".repeat(300)))
        assertEquals(178, lang.length)
        assertTrue(lang.endsWith("…"))
    }
}
