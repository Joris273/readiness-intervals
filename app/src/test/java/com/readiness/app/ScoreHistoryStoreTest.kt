package com.readiness.app

import com.readiness.app.data.ScoreHistory
import com.readiness.app.data.ScoreHistoryStore
import com.readiness.app.data.TolerantMap
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Lesefehler dürfen den Score-Verlauf nicht löschen — „leer" und „unlesbar" sind verschiedene Zustände. */
class ScoreHistoryStoreTest {

    private fun tempFile(): File {
        val dir = Files.createTempDirectory("scorehist").toFile().also { it.deleteOnExit() }
        return File(dir, "scores_base.json")
    }

    @Test fun fehlendeDateiIstLeerOhneSicherungskopie() {
        val f = tempFile()
        val store = ScoreHistoryStore(f)
        assertEquals(emptyMap<String, Int>(), store.load())
        store.record("2026-12-09", 70, "2026-06-01", overwrite = true)
        assertEquals(mapOf("2026-12-09" to 70), store.load())
        assertFalse(File(f.parentFile, f.name + ".bad").exists())
    }

    @Test fun unlesbareDateiWirdGesichertStattGeloescht() {
        val f = tempFile()
        val broken = "{\"2026-12-01\": 80, KAPUTT"
        f.writeText(broken)
        val store = ScoreHistoryStore(f)

        assertEquals(emptyMap<String, Int>(), store.load())
        // Vor dem Schreiben liegt die Kopie bereits da — der Rohinhalt ist nicht verloren.
        assertEquals(broken, File(f.parentFile, f.name + ".bad").readText())

        store.record("2026-12-09", 66, "2026-06-01", overwrite = true)
        val bad = File(f.parentFile, f.name + ".bad").readText()
        assertEquals(broken, bad)
        assertEquals(mapOf("2026-12-09" to 66), store.load())
    }

    @Test fun leereDateiIstKeinLesefehler() {
        val f = tempFile()
        f.writeText("")
        val store = ScoreHistoryStore(f)
        assertEquals(emptyMap<String, Int>(), store.load())
        assertFalse(File(f.parentFile, f.name + ".bad").exists())
    }

    @Test fun vorhandenerMorgenwertBleibtOhneUeberschreiben() {
        val f = tempFile()
        val store = ScoreHistoryStore(f)
        store.record("2026-12-09", 70, "2026-06-01", overwrite = true)
        store.record("2026-12-09", 40, "2026-06-01", overwrite = false)
        assertEquals(70, store.load()["2026-12-09"])
    }

    @Test fun toleranterLeserUnterscheidetLeerVonDefekt() {
        val ser: KSerializer<Map<String, Int>> = MapSerializer(String.serializer(), Int.serializer())
        assertEquals(emptyMap<String, Int>(), TolerantMap.decode(null, ser).map)
        assertNull(TolerantMap.decode("  ", ser).bad)
        val r = TolerantMap.decode("{\"a\":1", ser)
        assertEquals(emptyMap<String, Int>(), r.map)
        assertEquals("{\"a\":1", r.bad)
        assertEquals(mapOf("a" to 1), TolerantMap.decode("{\"a\":1}", ser).map)
    }

    @Test fun morgenwertNurMitHeutigerMessungUndRohdatenVonHeute() {
        // Messung von heute (HRV, Ruhepuls oder Schlaf mit Alter 0) und Rohdaten von heute
        assertTrue(ScoreHistory.morningRecordAllowed("2026-12-09", "2026-12-09", 0, null, null))
        assertTrue(ScoreHistory.morningRecordAllowed("2026-12-09", "2026-12-09", 1, 0, null))
        assertTrue(ScoreHistory.morningRecordAllowed("2026-12-09", "2026-12-09", null, null, 0))
        // Nur gestrige Messungen: kein Einfrieren eines Vortageswerts
        assertFalse(ScoreHistory.morningRecordAllowed("2026-12-09", "2026-12-09", 1, 1, 1))
        assertFalse(ScoreHistory.morningRecordAllowed("2026-12-09", "2026-12-09", null, null, null))
        // Rohdaten von gestern: nie
        assertFalse(ScoreHistory.morningRecordAllowed("2026-12-08", "2026-12-09", 0, 0, 0))
        assertNull(ScoreHistory.classify(emptyMap(), null, "2026-12-09"))
    }
}
