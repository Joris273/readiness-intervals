package com.readiness.app

import com.readiness.app.data.IcuException
import com.readiness.app.ui.InputCheck
import com.readiness.app.ui.loadErrorText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class UiTextsTest {

    @Test fun athleteIdAllowsLettersAndDigitsOnly() {
        assertNull(InputCheck.athleteError(""))
        assertNull(InputCheck.athleteError("i12345"))
        assertNull(InputCheck.athleteError(" 0 "))
        assertNotNull(InputCheck.athleteError("i-12"))
        assertNotNull(InputCheck.athleteError("ä1"))
    }

    /* Die Anzeige im Feld und das Einlesen beim Speichern müssen zusammenpassen, auch wenn das
       Gerät eine andere Dezimal-Locale hat. */
    @Test fun sleepNeedTextIsGermanAndRoundTrips() {
        val old = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.US)
        try {
            assertEquals("7,5", InputCheck.sleepNeedText(7.5))
            assertEquals("8", InputCheck.sleepNeedText(8.0))
            assertEquals("7,25", InputCheck.sleepNeedText(7.25))
            assertEquals("", InputCheck.sleepNeedText(null))
            for (h in listOf(4.0, 7.5, 8.0, 7.25, 12.0)) {
                val shown = InputCheck.sleepNeedText(h)
                assertNull(InputCheck.sleepError(shown))
                assertEquals(h, shown.replace(',', '.').toDouble(), 1e-9)
            }
        } finally {
            java.util.Locale.setDefault(old)
        }
    }

    @Test fun sleepNeedBetweenFourAndTwelveHours() {
        assertNull(InputCheck.sleepError(""))
        assertNull(InputCheck.sleepError("8"))
        assertNull(InputCheck.sleepError("7,5"))
        assertNull(InputCheck.sleepError("4"))
        assertNull(InputCheck.sleepError("12"))
        assertNotNull(InputCheck.sleepError("3,9"))
        assertNotNull(InputCheck.sleepError("12,5"))
        assertNotNull(InputCheck.sleepError("acht"))
    }

    @Test fun authErrorsAskToCheckCredentials() {
        assertTrue(loadErrorText(IcuException(401, "HTTP 401 bei /athlete/0/wellness"), "x").contains("API-Key"))
        assertTrue(loadErrorText(IcuException(403, "HTTP 403 bei /athlete/0"), null).contains("API-Key"))
    }

    @Test fun rateLimitIsExplained() {
        assertTrue(loadErrorText(IcuException(429, "HTTP 429 bei /x"), null).contains("drosselt"))
    }

    @Test fun otherHttpErrorsKeepTheCode() {
        val t = loadErrorText(IcuException(503, "HTTP 503 bei /x"), null)
        assertTrue(t.contains("HTTP 503"))
        assertFalse(t.contains("bei /x"))
    }

    @Test fun offlineNamesTheShownStand() {
        val t = loadErrorText(IOException("Unable to resolve host"), "gestern, 21:14 Uhr")
        assertEquals("Keine Verbindung — gezeigt wird der Stand von gestern, 21:14 Uhr.", t)
    }

    @Test fun offlineWithoutStandSaysSo() {
        assertTrue(loadErrorText(IOException("timeout"), null).contains("noch kein gespeicherter Stand"))
    }

    @Test fun unknownErrorsDoNotShowRawException() {
        val t = loadErrorText(IllegalStateException("boom"), null)
        assertFalse(t.contains("boom"))
        assertFalse(t.contains("IllegalStateException"))
    }
}
