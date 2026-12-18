package com.readiness.app

import com.readiness.app.data.ActivityDto
import com.readiness.app.data.AppJson
import com.readiness.app.data.SportSettingsDto
import com.readiness.app.data.WellnessDto
import com.readiness.app.repo.IcuMapper
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Feldnamen der API gegen das, was intervals.icu tatsächlich liefert. Die Beispiele sind der
 * Form echter Antworten nachgebildet (Dezember 2026): `icu_eftp` kommt dort nicht vor, die
 * eFTP steht je Einheit in `icu_pm_ftp` und je Tag in `sportInfo` der Wellness-Reihe.
 */
class IcuMapperTest {

    private fun activities(json: String) = AppJson.decodeFromString(ListSerializer(ActivityDto.serializer()), json)
    private fun wellness(json: String) = AppJson.decodeFromString(ListSerializer(WellnessDto.serializer()), json)
    private fun settings(json: String) = AppJson.decodeFromString(ListSerializer(SportSettingsDto.serializer()), json)

    private val rideSettings = settings("""[{"types":["Ride","VirtualRide"],"ftp":300,"indoor_ftp":292,"lthr":152,"max_hr":172,"mmp_model":null}]""")

    @Test fun eftpJeEinheitAusDemLeistungsmodell() {
        val acts = activities("""[
            {"id":"a1","type":"VirtualRide","start_date_local":"2026-07-20T18:00:00","moving_time":3600,"icu_training_load":70,"icu_pm_ftp":268,"icu_rolling_ftp":284},
            {"id":"a2","type":"Ride","start_date_local":"2026-07-21T09:00:00","moving_time":7200,"icu_training_load":120},
            {"id":"a3","type":"Ride","start_date_local":"2026-07-22T09:00:00","moving_time":7200,"icu_training_load":90,"icu_eftp":281,"icu_pm_ftp":250}
        ]""")
        val s = IcuMapper.map(emptyList(), acts, rideSettings, today = TODAY).sessions.associateBy { it.id }
        assertEquals(268.0, s.getValue("a1").eftp!!, 1e-9)
        assertNull(s.getValue("a2").eftp)
        assertEquals("icu_eftp geht vor, falls die API es doch liefert", 281.0, s.getValue("a3").eftp!!, 1e-9)
        assertTrue("Feld muss im Abruf angefordert werden", "icu_pm_ftp" in ActivityDto.FIELDS.split(","))
    }

    @Test fun aktuelleEftpAusDerWellnessReihe() {
        val wl = wellness("""[
            {"id":"${d(2)}","ctl":44.0,"atl":42.0,"sportInfo":[{"type":"Ride","eftp":286.3,"wPrime":18000,"pMax":900}]},
            {"id":"${d(1)}","ctl":43.5,"atl":41.0,"sportInfo":[{"type":"Run","eftp":310.0},{"type":"Ride","eftp":281.6}]},
            {"id":"${d(0)}","ctl":43.0,"atl":40.0}
        ]""")
        val t = IcuMapper.map(wl, emptyList(), rideSettings, today = TODAY).thresholds
        assertEquals(300, t.outdoorFtp)
        assertEquals("jüngster Rad-Wert, nicht der Lauf-Wert", 282, t.eftp)
        assertNull("eFTP unter der FTP ist kein Anlass für den Hinweis", t.staleMessage)
    }

    @Test fun eftpRueckfallAufDieEinheitenDerLetztenSechsWochen() {
        val acts = activities("""[
            {"id":"alt","type":"Ride","start_date_local":"${d(60)}T09:00:00","icu_pm_ftp":325},
            {"id":"neu","type":"Ride","start_date_local":"${d(10)}T09:00:00","icu_pm_ftp":310},
            {"id":"lauf","type":"Run","start_date_local":"${d(5)}T09:00:00","icu_pm_ftp":345}
        ]""")
        val t = IcuMapper.map(emptyList(), acts, rideSettings, today = TODAY).thresholds
        assertEquals(310, t.eftp)
        assertTrue("3 % über der FTP löst den Hinweis aus", t.staleMessage != null)
    }

    @Test fun tageslastAusCtlLoad() {
        val wl = wellness("""[{"id":"${d(1)}","ctl":50.0,"atl":48.0,"ctlLoad":23.0,"atlLoad":23.0},{"id":"${d(0)}","ctl":49.0,"atl":45.0}]""")
        val days = IcuMapper.map(wl, emptyList(), rideSettings, today = TODAY).wellness
        assertEquals(23.0, days[0].load!!, 1e-9)
        assertNull(days[1].load)
    }
}
