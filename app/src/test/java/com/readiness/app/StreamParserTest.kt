package com.readiness.app

import com.readiness.app.data.StreamParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Antwortform der Streams-API. Eine NICHT erkannte Form ist ein Fehlschlag (Exception), kein
 * Leerergebnis — sonst würde die Einheit dauerhaft als „ohne Kraftdaten" gespeichert.
 */
class StreamParserTest {

    @Test fun arrayFormMitDaten() {
        val m = StreamParser.parse("""[{"type":"watts","data":[100,null,250]},{"type":"time","data":[0,1,2]}]""")
        assertEquals(listOf(100.0, null, 250.0), m["watts"])
        assertEquals(listOf(0.0, 1.0, 2.0), m["time"])
    }

    @Test fun objektFormProTyp() {
        val m = StreamParser.parse("""{"watts":{"data":[120,130]},"heartrate":{"data":[140]}}""")
        assertEquals(listOf(120.0, 130.0), m["watts"])
        assertEquals(listOf(140.0), m["heartrate"])
    }

    @Test fun erkanntesLeerergebnisIstKeinFehler() {
        assertTrue(StreamParser.parse("[]").isEmpty())
        assertTrue(StreamParser.parse("{}").isEmpty())
    }

    @Test fun typOhneDatenWirdUebergangen() {
        val m = StreamParser.parse("""[{"type":"watts"},{"type":"time","data":[1]}]""")
        assertEquals(null, m["watts"])
        assertEquals(listOf(1.0), m["time"])
    }

    @Test fun nullIstFehlschlag() = assertThrowsFailure("null")

    @Test fun skalarIstFehlschlag() = assertThrowsFailure("\"fehler\"")

    @Test fun fehlerobjektIstFehlschlag() = assertThrowsFailure("""{"error":"not found"}""")

    @Test fun arrayElementOhneTypIstFehlschlag() = assertThrowsFailure("""[{"data":[1,2]}]""")

    @Test fun arrayElementKeinObjektIstFehlschlag() = assertThrowsFailure("""[1,2,3]""")

    @Test fun kaputtesJsonIstFehlschlag() = assertThrowsFailure("{\"watts\":")

    private fun assertThrowsFailure(body: String) {
        try {
            StreamParser.parse(body)
            fail("Erwartet: Fehlschlag für $body")
        } catch (expected: Exception) {
            // gewollt
        }
    }
}
