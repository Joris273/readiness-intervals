package com.readiness.app

import com.readiness.app.repo.accountIsOtherAthlete
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wann gelten die lokalen Daten als die eines anderen Athleten? Ein neu erzeugter Schlüssel
 * oder das Nachtragen der eigenen Kennung darf Verlauf und Kraft-Cache nicht kosten.
 */
class AccountChangeTest {
    @Test fun gleichesFeldIstKeinWechsel() {
        assertFalse(accountIsOtherAthlete("0", "0", null))
        assertFalse(accountIsOtherAthlete("0", "0", "i111"))
        assertFalse(accountIsOtherAthlete("i111", "i111", "i111"))
    }

    @Test fun eigeneKennungNachtragenIstKeinWechsel() {
        assertFalse(accountIsOtherAthlete("0", "i111", "i111"))
        assertFalse(accountIsOtherAthlete("0", "I111", "i111"))
    }

    /* „0" ist hier nicht entscheidbar — das fängt der Abruf über die Profil-Kennung ab. */
    @Test fun zurueckAufNullIstHierKeinWechsel() =
        assertFalse(accountIsOtherAthlete("i111", "0", "i111"))

    @Test fun andereKennungIstEinWechsel() {
        assertTrue(accountIsOtherAthlete("i111", "i222", "i111"))
        assertTrue(accountIsOtherAthlete("0", "i222", "i111"))
        assertTrue(accountIsOtherAthlete("0", "i222", null))
    }
}
