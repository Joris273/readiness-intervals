package com.readiness.app

import com.readiness.app.data.AtomicWrite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Atomares Schreiben: ein Leser sieht immer einen vollständigen Stand. */
class AtomicWriteTest {

    private fun tempDir(): File = Files.createTempDirectory("atomic").toFile().also { it.deleteOnExit() }

    @Test fun ersetztVollstaendigUndHinterlaesstKeineTempDatei() {
        val dir = tempDir()
        val f = File(dir, "torque.json")
        AtomicWrite.write(f, "{\"v\":1}")
        AtomicWrite.write(f, "{\"v\":2}")
        assertEquals("{\"v\":2}", f.readText())
        assertFalse(File(dir, "torque.json.tmp").exists())
    }

    /* Fehlschlag im ECHTEN Schreibweg: der Temp-Pfad ist durch ein Verzeichnis belegt, also scheitert
       AtomicWrite schon beim Öffnen der Temp-Datei — bevor die Zieldatei angefasst wird. Die Zieldatei
       muss den alten, vollständigen Inhalt behalten. */
    @Test fun fehlgeschlagenesSchreibenLaesstZieldateiUnveraendert() {
        val dir = tempDir()
        val f = File(dir, "torque.json")
        AtomicWrite.write(f, "{\"v\":1,\"d\":{}}")
        File(dir, "torque.json.tmp").mkdir()
        val failed = runCatching { AtomicWrite.write(f, "{\"v\":2}") }.isFailure
        assertTrue("Schreiben muss scheitern", failed)
        assertEquals("{\"v\":1,\"d\":{}}", f.readText())
    }

    /* Ein Absturz MITTEN im Schreiben lässt sich im Prozess nicht erzeugen. Geprüft wird deshalb, was
       danach gilt: eine zurückgelassene, halb geschriebene Temp-Datei wird vom nächsten regulären
       Schreibvorgang überschrieben und entfernt, und die Zieldatei bleibt bis dahin lesbar. */
    @Test fun zurueckgelasseneTempDateiWirdBeimNaechstenSchreibenEntfernt() {
        val dir = tempDir()
        val f = File(dir, "torque.json")
        AtomicWrite.write(f, "{\"v\":1,\"d\":{}}")
        File(dir, "torque.json.tmp").writeText("{\"v\":2,\"d\":{\"a1\":")
        assertEquals("{\"v\":1,\"d\":{}}", f.readText())
        AtomicWrite.write(f, "{\"v\":3}")
        assertEquals("{\"v\":3}", f.readText())
        assertFalse(File(dir, "torque.json.tmp").exists())
    }
}
