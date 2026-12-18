package com.readiness.app

import com.readiness.app.data.clockOf
import com.readiness.app.data.dayFull
import com.readiness.app.data.dayShort
import com.readiness.app.data.isCurrentDay
import com.readiness.app.data.standPhrase
import com.readiness.app.data.standShort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class DateTextTest {

    private val utc: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 12, 9)

    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, utc).toInstant().toEpochMilli()

    @Test fun dayShortIsDayThenMonth() {
        assertEquals("09.12.", dayShort("2026-12-09"))
        assertEquals("29.09.", dayShort("2026-09-29"))
    }

    @Test fun dayFullHasYear() {
        assertEquals("09.12.2026", dayFull("2026-12-09"))
    }

    @Test fun unreadableDatesStayUnchanged() {
        assertEquals("kaputt", dayShort("kaputt"))
        assertEquals("kaputt", dayFull("kaputt"))
        assertEquals("", dayShort(null))
        assertEquals("", dayFull(null))
    }

    @Test fun currentDayOnlyForToday() {
        assertTrue(isCurrentDay(ms(2026, 12, 9, 10, 0), today, utc))
        assertFalse(isCurrentDay(ms(2026, 12, 8, 23, 59), today, utc))
        assertFalse(isCurrentDay(ms(2026, 12, 10, 0, 1), today, utc))
    }

    @Test fun neverComputedIsNotCurrent() {
        assertFalse(isCurrentDay(0L, today, utc))
    }

    @Test fun clockIsHoursAndMinutes() {
        assertEquals("09:05", clockOf(ms(2026, 12, 9, 9, 5), utc))
    }

    @Test fun standPhraseNamesTodayYesterdayOrDate() {
        assertEquals("heute, 10:00 Uhr", standPhrase(ms(2026, 12, 9, 10, 0), today, utc))
        assertEquals("gestern, 21:14 Uhr", standPhrase(ms(2026, 12, 8, 21, 14), today, utc))
        assertEquals("05.12.2026, 07:30 Uhr", standPhrase(ms(2026, 12, 5, 7, 30), today, utc))
        assertEquals("unbekannt", standPhrase(0L, today, utc))
    }

    @Test fun standShortForWidget() {
        assertEquals("gestern", standShort(ms(2026, 12, 8, 21, 14), today, utc))
        assertEquals("05.12.", standShort(ms(2026, 12, 5, 7, 30), today, utc))
    }
}
