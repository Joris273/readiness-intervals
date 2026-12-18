package com.readiness.app

import com.readiness.app.data.TorqueStore
import com.readiness.app.domain.AnalysisConfig
import com.readiness.app.domain.Thresholds
import com.readiness.app.repo.TorqueRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Kraft-Cache: ein Stream-Abruf je Einheit, und die Drehmomentarbeit steht danach in JEDEM
 * Auswertungspfad zur Verfügung.
 *
 * Der Fehler dahinter: die Drehmomentarbeit kam aus einem zweiten, ungecachten Abruf, der nur
 * mit Stream-Budget lief. Widget-Lauf, Zyklenwechsel und Tageseintrag rechneten ohne sie —
 * eine Kraftausdauer-Einheit von gestern war dann je nach Codepfad ein harter Reiz oder keiner.
 */
class TorqueCacheTest {

    private fun cacheFile(): File = File.createTempFile("torque", ".json").also { it.delete(); it.deleteOnExit() }

    /** 60 min, davon 20 min bei 270 W und 60 rpm — Sweet-Spot-Kraftausdauer bei FTP 295. */
    private fun k3Stream(): Map<String, List<Double?>> {
        val n = 3600
        fun block(i: Int) = i in 600 until 1800
        return mapOf(
            "watts" to List<Double?>(n) { if (block(it)) 270.0 else 150.0 },
            "cadence" to List<Double?>(n) { if (block(it)) 60.0 else 90.0 },
            "heartrate" to List<Double?>(n) { if (block(it)) 158.0 else 125.0 },
            "time" to List<Double?>(n) { it.toDouble() },
        )
    }

    /** Sweet Spot liegt in Z3: ohne die Drehmomentarbeit gibt es hier KEINEN harten Reiz. */
    private fun k3Ride(ago: Int) = ride(ago, 80.0, 0.80, 3600.0, mapOf(2 to 2400, 3 to 1200))

    private val cfg = AnalysisConfig()

    /* Drosselt der Server (429), endet der Lauf nach der ersten Anfrage — die übrigen Einheiten
       bleiben offen, statt eine nach der anderen gegen die Sperre zu laufen. */
    @Test fun drosselungBeendetDenLauf() {
        var calls = 0
        val repo = TorqueRepository({ calls++; throw com.readiness.app.data.IcuException(429, "HTTP 429") }, TorqueStore(cacheFile()))
        val r = repo.enrich(listOf(k3Ride(3), k3Ride(4), k3Ride(5)), THRESHOLDS, cfg, TODAY, budget = 6)
        assertEquals(1, calls)
        assertEquals(3, r.scan.missing)
    }

    /* Ein dauerhaft scheiternder Stream von gestern wird nicht in jedem Schritt erneut geholt. */
    @Test fun gescheiterterDringenderAbrufWirdNichtSofortWiederholt() {
        var calls = 0
        val repo = TorqueRepository({ calls++; throw java.io.IOException("kein Netz") }, TorqueStore(cacheFile()))
        repeat(5) { repo.enrich(listOf(k3Ride(1)), THRESHOLDS, cfg, TODAY, budget = 0) }
        assertEquals(1, calls)
    }

    @Test fun einAbrufUndDanachInJedemPfadVorhanden() {
        var calls = 0
        val repo = TorqueRepository({ calls++; k3Stream() }, TorqueStore(cacheFile()))
        val ss = listOf(k3Ride(1))

        val full = repo.enrich(ss, THRESHOLDS, cfg, TODAY, budget = 6)
        assertEquals(1200, full.sessions[0].torqueWorkSec)
        assertEquals(1, calls)

        // Widget-Lauf (kein Budget) und reine Neuauswertung (kein Netz): gleicher Wert, kein Abruf
        val light = repo.enrich(ss, THRESHOLDS, cfg, TODAY, budget = 0)
        val offline = repo.enrich(ss, THRESHOLDS, cfg, TODAY, budget = 0, allowNetwork = false)
        assertEquals(1200, light.sessions[0].torqueWorkSec)
        assertEquals(1200, offline.sessions[0].torqueWorkSec)
        assertEquals(1, calls)

        // … und damit dieselbe Bewertung: gestern harter Reiz, gleicher Abzug
        val a = evaluate(full.sessions); val b = evaluate(offline.sessions)
        assertTrue(a.loadHistory.hardYesterday && b.loadHistory.hardYesterday)
        assertEquals(a.score, b.score)
        // Gegenprobe: ohne Drehmomentarbeit wäre derselbe Tag kein harter Reiz
        assertFalse(evaluate(ss).loadHistory.hardYesterday)
    }

    @Test fun cacheUeberlebtDenProzess() {
        val file = cacheFile()
        TorqueRepository({ k3Stream() }, TorqueStore(file)).enrich(listOf(k3Ride(1)), THRESHOLDS, cfg, TODAY, budget = 6)
        val fresh = TorqueRepository({ error("kein Abruf erwartet") }, TorqueStore(file))
        val r = fresh.enrich(listOf(k3Ride(1)), THRESHOLDS, cfg, TODAY, budget = 6)
        assertEquals(1200, r.sessions[0].torqueWorkSec)
        assertEquals(0, r.scan.missing)
    }

    /* Der schlanke Lauf holt eine NEUE Einheit von heute oder gestern trotzdem — sonst zeigte
       das Widget einen anderen Stand als die App. Ältere bleiben dem Nachladen überlassen. */
    @Test fun leichterLaufHoltNurHeuteUndGestern() {
        val fetched = mutableListOf<String>()
        val repo = TorqueRepository({ fetched += it; k3Stream() }, TorqueStore(cacheFile()))
        repo.enrich(listOf(k3Ride(0), k3Ride(1), k3Ride(5)), THRESHOLDS, cfg, TODAY, budget = 0)
        assertEquals(setOf("a0", "a1"), fetched.toSet())
        fetched.clear()
        repo.enrich(listOf(k3Ride(0), k3Ride(1), k3Ride(5)), THRESHOLDS, cfg, TODAY, budget = 0, allowNetwork = false)
        assertTrue(fetched.isEmpty())
    }

    /* Die Qualitätsserie schaut zehn Tage zurück: die Drehmomentarbeit zählt deshalb für jede
       gecachte Einheit, nicht nur für heute und gestern. */
    @Test fun drehmomentarbeitZaehltFuerDieGanzeSerie() {
        val repo = TorqueRepository({ k3Stream() }, TorqueStore(cacheFile()))
        val r = repo.enrich(listOf(k3Ride(1), k3Ride(2)), THRESHOLDS, cfg, TODAY, budget = 6)
        assertEquals(2, evaluate(r.sessions).loadHistory.qualityStreak)
    }

    /* Ein dauerhaft scheiternder Abruf darf weder das Budget blockieren noch endlos wiederholt werden. */
    @Test fun gescheiterterAbrufStelltSichHintenAn() {
        val fetched = mutableListOf<String>()
        val repo = TorqueRepository({ fetched += it; if (it == "a20") error("HTTP 500") else k3Stream() }, TorqueStore(cacheFile()))
        val ss = listOf(k3Ride(20), k3Ride(21))

        val first = repo.enrich(ss, THRESHOLDS, cfg, TODAY, budget = 1)
        assertEquals(listOf("a20"), fetched)
        assertEquals(2, first.scan.missing)

        val second = repo.enrich(ss, THRESHOLDS, cfg, TODAY, budget = 1)
        assertEquals(listOf("a20", "a21"), fetched)            // die andere Einheit kommt jetzt zuerst dran
        assertEquals(1, second.scan.missing)

        // danach bleibt nur der Gescheiterte offen: die Zahl sinkt nicht mehr, der Aufrufer bricht ab
        val third = repo.enrich(ss, THRESHOLDS, cfg, TODAY, budget = 1)
        assertEquals(1, third.scan.missing)
    }

    /* Ändert sich die FTP deutlich, verschiebt sich die 85-%-Schwelle: für die Tage der
       Belastungshistorie wird neu gezählt. */
    @Test fun ftpAenderungZaehltNeu() {
        var calls = 0
        val repo = TorqueRepository({ calls++; k3Stream() }, TorqueStore(cacheFile()))
        val ss = listOf(k3Ride(1))
        assertEquals(1200, repo.enrich(ss, THRESHOLDS, cfg, TODAY, budget = 6).sessions[0].torqueWorkSec)
        // 85 % von 330 W sind 280,5 W — die 270 W des Blocks liegen jetzt darunter
        val higher = Thresholds(330, 320, 300)
        assertEquals(0, repo.enrich(ss, higher, cfg, TODAY, budget = 6).sessions[0].torqueWorkSec)
        assertEquals(2, calls)
        // kleine Änderung (< 2 %): kein neuer Abruf
        repo.enrich(ss, Thresholds(333, 320, 300), cfg, TODAY, budget = 6)
        assertEquals(2, calls)
    }
}
