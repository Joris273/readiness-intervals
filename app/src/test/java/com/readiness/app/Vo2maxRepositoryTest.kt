package com.readiness.app

import com.readiness.app.data.ActivityDto
import com.readiness.app.data.AppJson
import com.readiness.app.data.IcuException
import com.readiness.app.data.RawBundle
import com.readiness.app.data.RideDto
import com.readiness.app.data.SportSettingsDto
import com.readiness.app.data.Vo2maxStore
import com.readiness.app.data.WellnessDto
import com.readiness.app.domain.CyclingVo2max
import com.readiness.app.domain.Vo2maxStatus
import com.readiness.app.repo.RecentStreams
import com.readiness.app.repo.Vo2maxRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * Abruf und Speicherung der Rad-VO2max gegen einen nachgebildeten Server: jede Fahrt genau einmal,
 * kein Verlust bei Netzfehlern, kein Abruf ohne Anlass. Alle Fahrten sind erfunden.
 */
class Vo2maxRepositoryTest {

    private fun file(): File = File.createTempFile("vo2max", ".json").also { it.delete(); it.deleteOnExit() }

    private fun dto(id: String, ago: Int, change: (RideDto) -> RideDto = { it }) = change(RideDto(
        id = id, type = "Ride", trainer = true, source = "UPLOAD", startDateLocal = "${d(ago)}T09:30:00", movingTime = 900.0,
        averageWatts = 200.0, averageHeartrate = 140.0, averageTemp = 20.0, weight = 75.0, maxHr = 190.0))

    /** Nachgebildeter Server: merkt sich jeden Abruf und wirft, was ein Test verlangt. */
    private class Server(var rides: List<RideDto>) {
        val lists = mutableListOf<Pair<String, String>>()
        val streams = mutableListOf<String>()
        var listError: Exception? = null
        val streamErrors = HashMap<String, Exception>()
        val data = HashMap<String, Map<String, List<Double?>>>()
        val rawHr = mutableListOf<String>()
        var rawError: Exception? = null
        val rawData = HashMap<String, Map<String, List<Double?>>>()

        fun list(oldest: String, newest: String): List<RideDto> {
            lists += oldest to newest
            listError?.let { throw it }
            return rides.filter { it.startDateLocal!!.take(10) in oldest..newest }
        }
        fun stream(id: String): Map<String, List<Double?>> {
            streams += id
            streamErrors[id]?.let { throw it }
            return data[id] ?: STEADY
        }
        /** Ungekappter Puls: eine eigene Anfrage mit eigener Reihe. */
        fun raw(id: String): Map<String, List<Double?>> {
            rawHr += id
            rawError?.let { throw it }
            return rawData.getValue(id)
        }
        fun forget() { lists.clear(); streams.clear(); rawHr.clear() }
    }

    private var clock = 1_000_000L
    private fun repo(server: Server, file: File = file()) = Vo2maxRepository(server::list, server::stream, server::raw, Vo2maxStore(file)) { clock }

    /** Rohdaten, wie sie der ohnehin vorhandene Abruf liefert (289 Tage). */
    private fun bundle(server: Server, wellness: List<WellnessDto> = emptyList(), settings: List<SportSettingsDto> = emptyList(),
                       ago: Int = 0) = RawBundle(day = d(ago), savedAt = 1, fetchDays = 289, wellness = wellness, sportSettings = settings,
        activities = server.rides.filter { it.startDateLocal!!.take(10) in d(289 + ago)..d(ago) }
            .map { ActivityDto(id = it.id, type = it.type, startDateLocal = it.startDateLocal) })

    /** Schritte wie im Hintergrundlauf: bis nichts mehr offen ist oder es nicht weitergeht. */
    private fun Vo2maxRepository.run(b: RawBundle, budget: Int = 6): Boolean {
        var open = Int.MAX_VALUE; var changed = false
        repeat(200) {
            val r = step(b, TODAY, budget); changed = changed || r.changed
            if (r.open == 0 || r.open >= open) return changed
            open = r.open
        }
        return changed
    }

    private fun Vo2maxRepository.status(b: RawBundle, ago: Int) = result(b).rides.single { it.date == d(ago) }.status

    // ---------------------------------------------------------------- Erststart und Alltag

    @Test fun ersterStartWertetZwoelfMonateAusNeuesteZuerst() {
        val s = Server((1..60).map { dto("r$it", it * 6) } + dto("alt", 366))
        val r = repo(s); val b = bundle(s)
        val first = r.step(b, TODAY, 6)
        assertEquals(listOf(d(365) to d(0)), s.lists)
        assertEquals(listOf("r1", "r2", "r3", "r4", "r5", "r6"), s.streams)
        assertEquals(54, first.open)
        assertTrue(first.changed)
        assertFalse(r.result(b).complete)
        assertEquals("nach dem ersten Schritt steht der aktuelle Wert", d(6), r.result(b).rides.last().date)

        r.run(b)
        val done = r.result(b)
        assertTrue(done.complete)
        assertEquals(60, done.rides.size)
        assertEquals("jede Fahrt genau einmal", 60, s.streams.size)
        assertEquals(60, s.streams.toSet().size)
        assertEquals("die Fahrtenliste nur einmal", 1, s.lists.size)
        assertEquals(CyclingVo2max.toScale(FakeRide().ride(900, 200.0, 140.0).estimate()!!.raw), done.levels.last().value, 1e-9)
    }

    @Test fun ohneNeueFahrtKeinEinzigerAbruf() {
        val s = Server(listOf(dto("a", 1), dto("b", 3))); val f = file()
        repo(s, f).run(bundle(s))
        s.forget()
        // auch nicht nach einem Neustart der App
        assertFalse(repo(s, f).run(bundle(s)))
        assertTrue(s.lists.isEmpty() && s.streams.isEmpty())
        assertEquals(2, repo(s, f).result(bundle(s)).rides.size)
    }

    @Test fun neueFahrtKostetEineListeUndEinenStream() {
        val s = Server(listOf(dto("a", 30), dto("b", 20))); val r = repo(s)
        r.run(bundle(s)); s.forget()
        s.rides = s.rides + dto("neu", 0)
        assertTrue(r.run(bundle(s)))
        assertEquals(listOf(d(0) to d(0)), s.lists)
        assertEquals(listOf("neu"), s.streams)
    }

    @Test fun andereSportartenBleibenAussenVor() {
        val s = Server(listOf(dto("rad", 5), dto("ebike", 4) { it.copy(type = "EBikeRide") }, dto("lauf", 3) { it.copy(type = "Run") },
            dto("rolle", 2) { it.copy(type = "VirtualRide") }))
        val r = repo(s); r.run(bundle(s)); r.run(bundle(s))
        assertEquals(setOf("rad", "rolle"), s.streams.toSet())
        assertEquals(1, s.lists.size)
        assertEquals(2, r.result(bundle(s)).rides.size)
    }

    // ---------------------------------------------------------------- Netz und Server

    @Test fun keinNetzVerliertNichtsUndFragtNichtDauernd() {
        val s = Server((1..10).map { dto("r$it", it) }); val f = file(); val r = repo(s, f); val b = bundle(s)
        s.listError = IOException("kein Netz")
        assertFalse(r.run(b))
        repeat(5) { r.step(b, TODAY, 6) }
        assertEquals("eine Minute lang kein weiterer Versuch", 1, s.lists.size)
        assertTrue(r.result(b).rides.isEmpty())

        clock += Vo2maxRepository.OFFLINE_PAUSE_MS
        s.listError = null
        s.streamErrors["r8"] = IOException("Abbruch mitten im Nachladen")
        r.run(b)
        assertEquals("was fertig war, ist gespeichert", 7, repo(s, f).result(b).rides.size)
        assertFalse(repo(s, f).result(b).complete)

        clock += Vo2maxRepository.OFFLINE_PAUSE_MS
        s.streamErrors.clear()
        r.run(b)
        assertEquals(10, r.result(b).rides.size)
        assertTrue(r.result(b).complete)
        assertEquals("nur die abgebrochene Fahrt wurde zweimal angefragt", 11, s.streams.size)
    }

    @Test fun drosselungUndAbgelehnterSchluesselPausierenLaenger() {
        for (code in listOf(429, 401)) {
            val s = Server((1..5).map { dto("r$it", it) }); val r = repo(s); val b = bundle(s)
            s.streamErrors["r1"] = IcuException(code, "HTTP $code")
            r.run(b); r.run(b)
            assertEquals(1, s.streams.size)
            clock += Vo2maxRepository.OFFLINE_PAUSE_MS; r.run(b)
            assertEquals("nach einer Minute noch nicht", 1, s.streams.size)
            // neuer Schlüssel in den Einstellungen: sofort weiter
            r.resume(); s.streamErrors.clear(); r.run(b)
            assertEquals(5, r.result(b).rides.size)
        }
    }

    @Test fun geloeschterStreamIstEndgueltigServerfehlerNicht() {
        val s = Server((1..4).map { dto("r$it", it) }); val r = repo(s); val b = bundle(s)
        s.streamErrors["r1"] = IcuException(404, "HTTP 404")
        s.streamErrors["r2"] = IcuException(500, "HTTP 500")
        r.run(b)
        assertEquals(Vo2maxStatus.NO_STREAM, r.status(b, 1))
        assertEquals("die übrigen Fahrten laufen weiter", 3, r.result(b).rides.size)

        s.streamErrors.clear(); s.forget(); r.run(b)
        assertTrue("die gescheiterte Fahrt ruht einige Stunden", s.streams.isEmpty())
        clock += Vo2maxRepository.RETRY_MS; r.run(b)
        assertEquals(listOf("r2"), s.streams)
        assertEquals(Vo2maxStatus.USED, r.status(b, 2))
    }

    @Test fun mehrereServerfehlerInFolgeBeendenDenLauf() {
        val s = Server((1..20).map { dto("r$it", it) }); val r = repo(s)
        s.rides.forEach { s.streamErrors[it.id] = IcuException(503, "HTTP 503") }
        r.run(bundle(s))
        assertEquals(Vo2maxRepository.MAX_ERRORS, s.streams.size)
    }

    // ---------------------------------------------------------------- Fahrten ohne verwertbare Daten

    @Test fun stravaFahrtenWerdenOhneAbrufGekennzeichnet() {
        // Von Strava-Aktivitäten kommt nur eine Hülle: Kennung, Datum, Herkunft
        val shell = RideDto(id = "s1", source = "STRAVA", startDateLocal = "${d(2)}T08:00:00")
        val s = Server(listOf(shell, dto("s2", 1) { it.copy(source = "STRAVA") }, dto("ok", 3)))
        val r = repo(s); val b = bundle(s); r.run(b); r.run(b)
        assertEquals(listOf("ok"), s.streams)
        assertEquals(1, s.lists.size)
        assertEquals(listOf(Vo2maxStatus.USED, Vo2maxStatus.STRAVA, Vo2maxStatus.STRAVA), r.result(b).rides.map { it.status })
    }

    @Test fun ohneLeistungOderHerzfrequenzKeinAbruf() {
        val s = Server(listOf(dto("p", 1) { it.copy(averageWatts = null) }, dto("h", 2) { it.copy(averageHeartrate = null) },
            dto("heiss", 3) { it.copy(trainer = false, averageTemp = 31.0) }, dto("kurz", 4) { it.copy(movingTime = 300.0) }))
        val r = repo(s); val b = bundle(s); r.run(b)
        assertTrue(s.streams.isEmpty())
        assertEquals(listOf(Vo2maxStatus.NO_STEADY, Vo2maxStatus.HOT, Vo2maxStatus.NO_HR, Vo2maxStatus.NO_POWER),
            r.result(b).rides.map { it.status })
        assertTrue(r.result(b).levels.isEmpty())
    }

    @Test fun fehlendeKanaeleImStreamNennenDenGrund() {
        val s = Server((1..4).map { dto("r$it", it) })
        s.data["r1"] = STEADY - "watts"; s.data["r2"] = STEADY - "heartrate"; s.data["r3"] = emptyMap()
        s.data["r4"] = FakeRide().ride(900, 200.0, 100.0).streams()        // Puls unter 70 % der HFmax
        val r = repo(s); val b = bundle(s); r.run(b)
        assertEquals(listOf(Vo2maxStatus.NO_STEADY, Vo2maxStatus.NO_STREAM, Vo2maxStatus.NO_HR, Vo2maxStatus.NO_POWER),
            r.result(b).rides.map { it.status })
    }

    // ---------------------------------------------------------------- Gewicht und HFmax

    @Test fun gewichtDerFahrtGehtVorDanachWellness() {
        val s = Server(listOf(dto("a", 10), dto("b", 20) { it.copy(weight = null) }))
        val w = listOf(WellnessDto(id = d(45), weight = 80.0), WellnessDto(id = d(25), weight = 72.0),
            WellnessDto(id = d(21), weight = null), WellnessDto(id = d(19), weight = 60.0))
        val r = repo(s); val b = bundle(s, wellness = w); r.run(b)
        assertEquals(listOf(72.0, 75.0), r.result(b).rides.map { it.kg })     // letzter Wert VOR der Fahrt, nicht der danach
    }

    @Test fun fehlendesGewichtWirdNachgetragenSobaldEsDaIst() {
        val s = Server(listOf(dto("ohne", 40) { it.copy(weight = null) }, dto("mit", 50)))
        val r = repo(s); val old = listOf(WellnessDto(id = d(80), weight = 72.0))      // älter als 30 Tage: zählt nicht
        val b = bundle(s, wellness = old); r.run(b)
        assertEquals(Vo2maxStatus.NO_WEIGHT, r.status(b, 40))
        assertEquals(listOf("mit"), s.streams)

        // allein deswegen fragt die App nicht nach …
        s.forget(); r.run(b); assertTrue(s.lists.isEmpty())
        // … aber beim nächsten Anlass wird die Fahrt mit angesehen
        s.rides = listOf(dto("ohne", 40), dto("mit", 50), dto("neu", 1))
        val b2 = bundle(s, wellness = old); r.run(b2)
        assertEquals(listOf(d(40) to d(0)), s.lists)
        assertEquals(setOf("ohne", "neu"), s.streams.toSet())
        assertEquals(Vo2maxStatus.USED, r.status(b2, 40))
    }

    @Test fun fehlendeHfmaxKommtAusDenRadEinstellungen() {
        val s = Server(listOf(dto("a", 1) { it.copy(maxHr = null) }))
        val run = SportSettingsDto(types = listOf("Run"), maxHr = 199.0)
        val b0 = bundle(s, settings = listOf(run)); val r0 = repo(s); r0.run(b0)
        assertEquals("die HFmax vom Laufen gilt nicht für das Rad", Vo2maxStatus.NO_MAX_HR, r0.status(b0, 1))
        assertTrue(s.streams.isEmpty())

        val b1 = bundle(s, settings = listOf(run, SportSettingsDto(types = listOf("Ride", "VirtualRide"), maxHr = 188.0)))
        val r1 = repo(s); r1.run(b1)
        assertEquals(188.0, r1.result(b1).rides.single().hrMax!!, 0.0)
    }

    @Test fun unmoeglicheAngabenGeltenAlsFehlend() {
        val s = Server(listOf(dto("kg", 1) { it.copy(weight = 0.0) }, dto("hf", 2) { it.copy(maxHr = 0.0) }))
        val r = repo(s); val b = bundle(s); r.run(b)
        assertEquals(listOf(Vo2maxStatus.NO_MAX_HR, Vo2maxStatus.NO_WEIGHT), r.result(b).rides.map { it.status })
    }

    // ---------------------------------------------------------------- Prüfung der HFmax

    private fun rawHr(peak: Double) = FakeRide().ride(600, 300.0, peak - 5).ride(20, 300.0, peak).ride(60, 100.0, peak - 5)
        .let { mapOf("time" to it.time, "raw_heartrate" to it.hr) }
    private fun Vo2maxRepository.top(b: RawBundle, ago: Int) = result(b).rides.single { it.date == d(ago) }.topHr

    /* intervals.icu kappt den Puls an der hinterlegten HFmax: 190 in der Liste kann 190 heißen oder mehr. */
    @Test fun nurFahrtenAnDerHfmaxHolenDenUngekapptenPuls() {
        val s = Server(listOf(dto("weit", 1) { it.copy(topHr = 188.0) }, dto("dran", 2) { it.copy(topHr = 189.0) }, dto("gekappt", 3) { it.copy(topHr = 190.0) },
            dto("ohne", 4), dto("strava", 5) { it.copy(source = "STRAVA", topHr = 190.0) }))
        s.rawData["dran"] = rawHr(189.0); s.rawData["gekappt"] = rawHr(194.0)
        val f = file(); val r = repo(s, f); val b = bundle(s); r.run(b)
        assertEquals(listOf("dran", "gekappt"), s.rawHr)
        assertEquals(listOf(188.0, 189.0, 194.0, null, null), (1..5).map { r.top(b, it) })
        assertEquals("die Auswertung selbst nutzt weiter die Reihe von intervals.icu", listOf("weit", "dran", "gekappt", "ohne"), s.streams)
        s.forget(); repo(s, f).run(b)
        assertTrue("auch das nur einmal", s.rawHr.isEmpty() && s.streams.isEmpty())
        assertEquals("nach einem Neustart noch da", 194.0, repo(s, f).top(b, 3)!!, 0.0)
    }

    /* Auch eine Fahrt, die sonst nicht zählt, belegt eine höhere HFmax. */
    @Test fun ungewerteteFahrtAnDerHfmaxZaehltFuerDiePruefung() {
        val s = Server(listOf(dto("heiss", 1) { it.copy(trainer = false, averageTemp = 31.0, topHr = 190.0) }))
        s.rawData["heiss"] = rawHr(193.0)
        val r = repo(s); val b = bundle(s); r.run(b)
        assertTrue(s.streams.isEmpty())
        assertEquals(Vo2maxStatus.HOT, r.status(b, 1)); assertEquals(193.0, r.top(b, 1)!!, 0.0)
    }

    /* Den Pulssensor nennt die API nicht. Ohne Leistung misst oft die Uhr am Handgelenk: keine Aussage zur HFmax. */
    @Test fun fahrtOhneLeistungZaehltNichtFuerDiePruefung() {
        val s = Server(listOf(dto("uhr", 1) { it.copy(averageWatts = null, topHr = 190.0) }, dto("null", 2) { it.copy(averageWatts = 0.0, topHr = 170.0) },
            dto("mit", 3) { it.copy(topHr = 170.0) }))
        val r = repo(s); val b = bundle(s); r.run(b)
        assertTrue(s.rawHr.isEmpty())
        assertEquals(listOf(null, null, 170.0), (1..3).map { r.top(b, it) })
    }

    @Test fun ohneGewichtFolgtDiePruefungErstMitDerAuswertung() {
        val s = Server(listOf(dto("a", 5) { it.copy(weight = null, topHr = 190.0) })); s.rawData["a"] = rawHr(193.0)
        val r = repo(s); r.run(bundle(s))
        s.rides += dto("neu", 4); r.run(bundle(s))
        assertTrue("nicht bei jeder neuen Fahrt wieder", s.rawHr.isEmpty())
        s.rides += dto("neuer", 3)
        val b = bundle(s, wellness = listOf(WellnessDto(id = d(6), weight = 75.0))); r.run(b)
        assertEquals(listOf("a"), s.rawHr)
        assertEquals(Vo2maxStatus.USED, r.status(b, 5)); assertEquals(193.0, r.top(b, 5)!!, 0.0)
    }

    @Test fun ohneUngekapptenPulsBleibtDieFahrtGewertetUndDerHoechstwertOffen() {
        val s = Server(listOf(dto("a", 1) { it.copy(topHr = 190.0) })); val r = repo(s); val b = bundle(s)
        s.rawError = IcuException(422, "HTTP 422")
        r.run(b); r.run(b)
        assertEquals(listOf("a"), s.rawHr)
        assertEquals(Vo2maxStatus.USED, r.status(b, 1)); assertNull(r.top(b, 1))
        // eine Störung mitten in der Spitze: kein belastbarer Wert, und der gekappte aus der Liste zählt erst recht nicht
        val t = Server(listOf(dto("a", 1) { it.copy(topHr = 190.0) })); val q = repo(t)
        t.rawData["a"] = FakeRide().ride(60, 300.0, 150.0).let { mapOf("time" to it.time, "raw_heartrate" to it.hr) }
        q.run(b); assertNull(q.top(b, 1))
    }

    @Test fun netzfehlerBeimUngekapptenPulsWirdNachgeholt() {
        for (error in listOf(IOException("Abbruch"), IcuException(429, "HTTP 429"), IcuException(500, "HTTP 500"))) {
            val s = Server(listOf(dto("a", 1) { it.copy(topHr = 190.0) })); val r = repo(s); val b = bundle(s)
            s.rawData["a"] = rawHr(192.0); s.rawError = error
            r.run(b); assertTrue("kein halbes Ergebnis", r.result(b).rides.isEmpty())
            s.rawError = null; clock += Vo2maxRepository.RETRY_MS; r.run(b)
            assertEquals(192.0, r.top(b, 1)!!, 0.0); assertEquals(Vo2maxStatus.USED, r.status(b, 1))
        }
    }

    @Test fun geaenderteSporteinstellungGiltSofortFuerDenGanzenVerlauf() {
        val s = Server((1..5).map { dto("r$it", it) }); val r = repo(s); r.run(bundle(s)); s.forget()
        val before = r.result(bundle(s))
        val b = bundle(s, settings = listOf(SportSettingsDto(types = listOf("Ride", "VirtualRide"), maxHr = 185.0))); r.run(b)
        val after = r.result(b)
        assertTrue("ohne neuen Abruf", s.lists.isEmpty() && s.streams.isEmpty())
        assertEquals(190.0, before.hrMax!!, 0.0); assertEquals(185.0, after.hrMax!!, 0.0)
        assertEquals(CyclingVo2max.toScale(FakeRide().ride(900, 200.0, 140.0).estimate(hrMax = 185.0)!!.raw), after.levels.last().value, 1e-9)
        // eine unmögliche Einstellung (etwa 250, um das Kappen abzuschalten) gilt nicht
        assertEquals(190.0, r.result(bundle(s, settings = listOf(SportSettingsDto(types = listOf("Ride"), maxHr = 250.0)))).hrMax!!, 0.0)
    }

    // ---------------------------------------------------------------- Speicher

    @Test fun anderesVerfahrenWertetAllesNeuAus() {
        val s = Server((1..5).map { dto("r$it", it) }); val f = file()
        repo(s, f).run(bundle(s)); s.forget()
        f.writeText(f.readText().replace("\"v\":${CyclingVo2max.VERSION}", "\"v\":${CyclingVo2max.VERSION - 1}"))
        repo(s, f).run(bundle(s))
        assertEquals(5, s.streams.size)
    }

    @Test fun unlesbareDateiWirdBeiseitegelegtUndNeuAufgebaut() {
        val s = Server(listOf(dto("a", 1))); val f = file(); val bad = File(f.parentFile, f.name + ".bad").also { it.deleteOnExit() }
        f.writeText("{\"v\":1,\"d\":{\"a\":")
        val r = repo(s, f); r.run(bundle(s))
        assertEquals(1, r.result(bundle(s)).rides.size)
        assertEquals("{\"v\":1,\"d\":{\"a\":", bad.readText())
    }

    @Test fun geloeschteFahrtenZaehlenNichtMehr() {
        val s = Server((1..6).map { dto("r$it", it) } + dto("frueher", 320)); val r = repo(s); r.run(bundle(s))
        s.rides = s.rides.filter { it.id != "r3" }
        assertEquals(6, r.result(bundle(s)).rides.size)
        assertTrue("älter als der Rohdaten-Abruf: nicht prüfbar, bleibt", r.result(bundle(s)).rides.any { it.date == d(320) })
        // Fahrt vom Tag des Abrufs: kann nach dem Abruf dazugekommen sein und bleibt ebenfalls
        s.rides = s.rides + dto("heute", 0); r.run(bundle(s))
        assertEquals(d(0), r.result(bundle(s).copy(activities = emptyList())).rides.last().date)
    }

    @Test fun kontowechselVergisstAlles() {
        val s = Server((1..5).map { dto("r$it", it) }); val f = file(); val r = repo(s, f)
        r.step(bundle(s), TODAY, 2); r.reset()
        assertFalse(f.exists())
        assertTrue(r.result(bundle(s)).rides.isEmpty())
        assertEquals(0, r.result(bundle(s)).open)
    }

    // ---------------------------------------------------------------- Transport

    @Test fun kraftdatenUndVo2maxTeilenSichDenStream() {
        val calls = mutableListOf<String>()
        val shared = RecentStreams(capacity = 2) { calls += it; STEADY }
        shared.get("a"); shared.get("a"); shared.get("b"); shared.get("a")
        assertEquals(listOf("a", "b"), calls)
        shared.get("c"); shared.get("b")                                   // „b“ war am längsten ungenutzt und fiel heraus
        assertEquals(listOf("a", "b", "c", "b"), calls)
        val failing = RecentStreams { calls += it; throw IOException() }
        repeat(2) { runCatching { failing.get("x") } }
        assertEquals("ein Fehlschlag wird nicht gemerkt", 2, calls.count { it == "x" })
    }

    @Test fun fahrtenlisteLiestDieFelderDerApi() {
        val r = AppJson.decodeFromString(RideDto.serializer(), """{"id":"i1","type":"VirtualRide","trainer":null,"source":"UPLOAD",
            "start_date_local":"2026-07-01T07:15:00","moving_time":3600,"icu_average_watts":181,"average_heartrate":131.5,"max_heartrate":176,
            "average_temp":21,"icu_weight":74.2,"athlete_max_hr":188,"unbekannt":[1]}""")
        assertTrue(r.indoor); assertFalse(r.fromStrava)
        assertEquals(181.0, r.averageWatts!!, 0.0); assertEquals(74.2, r.weight!!, 0.0); assertEquals(188.0, r.maxHr!!, 0.0)
        assertEquals(176.0, r.topHr!!, 0.0)
        assertTrue("jedes gelesene Feld wird auch angefordert", listOf("max_heartrate", "athlete_max_hr", "icu_weight", "average_temp").all { it in RideDto.FIELDS.split(",") })
        val shell = AppJson.decodeFromString(RideDto.serializer(), """{"id":"9","source":"STRAVA","start_date_local":"2026-07-01T07:15:00","_note":"x"}""")
        assertTrue(shell.fromStrava); assertNull(shell.type); assertFalse(shell.indoor)
    }

    private companion object {
        /** 15 Minuten gleichmäßig: 200 W bei 140/min. */
        val STEADY: Map<String, List<Double?>> = FakeRide().ride(900, 200.0, 140.0).streams()
    }
}
