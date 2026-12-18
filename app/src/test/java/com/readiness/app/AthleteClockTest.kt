package com.readiness.app

import com.readiness.app.data.AthleteClock
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** „Heute" des Athleten: Kalendertag in seiner Zeitzone, nicht in der des Telefons. */
class AthleteClockTest {

    private val berlin = ZoneId.of("Europe/Berlin")
    private val newYork = ZoneId.of("America/New_York")
    /* 2026-12-08 23:30 UTC = 2026-12-09 00:30 in Berlin, 2026-12-08 18:30 in New York */
    private val mitternachtNah = Instant.parse("2026-12-08T23:30:00Z").toEpochMilli()

    @Test fun zonenwechselUmMitternacht() {
        assertEquals(LocalDate.of(2026, 12, 9), AthleteClock.today(berlin, mitternachtNah))
        assertEquals(LocalDate.of(2026, 12, 8), AthleteClock.today(newYork, mitternachtNah))
    }

    @Test fun todayForUeberDenNamen() {
        assertEquals(LocalDate.of(2026, 12, 9), AthleteClock.todayFor("Europe/Berlin", mitternachtNah))
        assertEquals(LocalDate.of(2026, 12, 8), AthleteClock.todayFor("America/New_York", mitternachtNah))
    }

    @Test fun ungueltigeZoneFaelltAufSystemzoneZurueck() {
        val fallback = ZoneId.of("Asia/Tokyo")
        assertEquals(fallback, AthleteClock.zoneOf("Mars/Olympus", fallback))
        assertEquals(fallback, AthleteClock.zoneOf("   ", fallback))
        assertEquals(fallback, AthleteClock.zoneOf(null, fallback))
        assertEquals(berlin, AthleteClock.zoneOf(" Europe/Berlin ", fallback))
    }

    @Test fun ungueltigeZoneLiefertTagDerSystemzone() {
        val expected = AthleteClock.today(ZoneId.systemDefault(), mitternachtNah)
        assertEquals(expected, AthleteClock.todayFor("Mars/Olympus", mitternachtNah))
    }
}
