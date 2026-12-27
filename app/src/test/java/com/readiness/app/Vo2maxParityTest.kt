package com.readiness.app

import com.readiness.app.data.ActivityDto
import com.readiness.app.data.AppJson
import com.readiness.app.data.RawBundle
import com.readiness.app.data.RideDto
import com.readiness.app.data.StreamParser
import com.readiness.app.data.Vo2maxStore
import com.readiness.app.domain.CyclingVo2max
import com.readiness.app.domain.Vo2maxStatus
import com.readiness.app.repo.Vo2maxRepository
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.util.zip.GZIPInputStream
import kotlin.math.abs

/**
 * Gegenprobe an echten Fahrten: Kotlin und die Python-Referenz (tools/vo2max/method.py) rechnen auf
 * denselben Sekundendaten dasselbe, höchstens 0,1 ml/kg/min auseinander.
 *
 * Die Fahrten liegen nur lokal unter `Daten/` und gehören nicht ins Repository. Fehlt der Ordner,
 * werden die Tests übersprungen. Ausgegeben werden nur Anzahl und größte Abweichung.
 */
class Vo2maxParityTest {

    @Serializable private data class Expected(val raw: Double, val windows: Int, val hr_share: Double)
    @Serializable private data class Row(val id: String, val day: Long, val hr_max: Double, val kg: Double, val indoor: Boolean,
                                         val temp: Double? = null, val result: Expected? = null, val peak: Double? = null, val raw_peak: Double? = null)
    @Serializable private data class Shown(val day: Long, val value: Double, val mass: Double)
    @Serializable private data class Reference(val version: Int, val rides: List<Row>, val history: List<Shown>)

    private val work = File(System.getenv("VO2MAX_WORK") ?: "../Daten/_arbeit")
    private fun unzip(f: File) = GZIPInputStream(f.inputStream().buffered()).use { it.readBytes().decodeToString() }
    private fun streams(id: String) = StreamParser.parse(unzip(File(work, "icu/streams/$id.json.gz")))
    private fun rawHeartRate(id: String) = StreamParser.parse(unzip(File(work, "icu/rawhr/$id.json.gz")))

    private fun reference(): Reference {
        val f = File(work, "parity.json")
        assumeTrue("keine lokalen Vergleichsdaten — übersprungen", f.exists())
        return AppJson.decodeFromString(Reference.serializer(), f.readText()).also { assertEquals(CyclingVo2max.VERSION, it.version) }
    }

    @Test fun jedeFahrtWieInPython() {
        val ref = reference()
        val worst = ref.rides.parallelStream().mapToDouble { r ->
            val st = streams(r.id)
            val e = CyclingVo2max.estimate(st.getValue("time"), st["watts"].orEmpty(), st["heartrate"].orEmpty(), r.hr_max, r.kg)
            assertEquals("verwertbar oder nicht: ${r.id}", r.result == null, e == null)
            if (e == null) 0.0 else {
                assertEquals(r.id, r.result!!.windows, e.windows)
                assertEquals(r.id, r.result.hr_share, e.hrShare, 1e-9)
                abs(e.raw - r.result.raw)
            }
        }.max().asDouble
        println("GEGENPROBE je Fahrt: ${ref.rides.size} Fahrten, größte Abweichung $worst ml/kg/min")
        assertTrue("Abweichung $worst", worst <= 0.1)

        fun gap(a: Double?, b: Double?) = if (a == null || b == null) (if (a == b) 0.0 else Double.MAX_VALUE) else abs(a - b)
        val peak = ref.rides.parallelStream().mapToDouble { r ->
            val st = streams(r.id); val raw = if (r.raw_peak != null) rawHeartRate(r.id) else null
            maxOf(gap(CyclingVo2max.peakHr(st.getValue("time"), st["heartrate"].orEmpty()), r.peak),
                if (raw == null) 0.0 else gap(CyclingVo2max.peakHr(raw.getValue("time"), raw.getValue("raw_heartrate")), r.raw_peak))
        }.max().asDouble
        println("GEGENPROBE höchster Puls: ${ref.rides.count { it.peak != null }} Fahrten, davon ${ref.rides.count { it.raw_peak != null }} ungekappt, größte Abweichung $peak")
        assertTrue("höchster Puls $peak", peak <= 1e-9)

        val used = ref.rides.filter { it.result != null && !CyclingVo2max.isHot(it.indoor, it.temp) }
        val h = CyclingVo2max.history(used.map { CyclingVo2max.Point(it.day, it.result!!.raw, CyclingVo2max.weightOf(it.result.windows)) })
        assertEquals(ref.history.map { it.day }, h.map { it.day })
        val gap = h.zip(ref.history).maxOf { (a, b) -> maxOf(abs(a.value - b.value), abs(a.mass - b.mass)) }
        println("GEGENPROBE Verlauf: ${h.size} Stände, größte Abweichung $gap")
        assertTrue("Abweichung $gap", gap <= 0.1)
    }

    /* Der ganze Weg wie im Betrieb: Fahrtenliste und Streams aus Intervals.icu durch Abruf, Auswertung
       und Speicher der App. Der Stand der Python-Fassung nutzt die ganze Vorgeschichte, der der App nur
       zwölf Monate — bei 14 Tagen Zeitkonstante darf das am Ende keinen Unterschied machen. */
    @Test fun ganzerWegWieImBetrieb() {
        val ref = reference()
        val text = unzip(File(work, "icu/activities.json.gz"))
        val rides = AppJson.decodeFromString(ListSerializer(RideDto.serializer()), text)
        val raw = AppJson.decodeFromString(ListSerializer(ActivityDto.serializer()), text)
        val today = LocalDate.parse(rides.maxOf { it.startDateLocal!!.take(10) })
        fun <T> List<T>.since(days: Long, date: (T) -> String?) = filter { (date(it) ?: "") >= today.minusDays(days).toString() }

        val bundle = RawBundle(day = today.toString(), savedAt = 1, fetchDays = 289, activities = raw.since(289) { it.startDateLocal })
        val file = File.createTempFile("vo2max", ".json").also { it.delete(); it.deleteOnExit() }
        val calls = HashSet<String>(); val rawCalls = HashSet<String>()
        val repo = Vo2maxRepository({ from, _ -> rides.filter { it.startDateLocal!! >= from } },
            { id -> assertTrue("zweimal geholt: $id", calls.add(id)); streams(id) },
            { id -> assertTrue("zweimal geholt: $id", rawCalls.add(id)); rawHeartRate(id) }, Vo2maxStore(file))
        var steps = 0
        while (repo.step(bundle, today, 6).open > 0) assertTrue(++steps < 500)

        val r = repo.result(bundle)
        val expected = ref.rides.filter { it.day >= today.toEpochDay() - CyclingVo2max.HISTORY_DAYS && it.result != null && !CyclingVo2max.isHot(it.indoor, it.temp) }
        val used = r.rides.filter { it.status == Vo2maxStatus.USED }
        assertEquals("dieselben Fahrten gewertet", expected.map { it.day }, used.map { it.day })
        val gap = used.zip(expected).maxOf { (a, b) -> abs(a.raw!! - b.result!!.raw) }
        val last = abs(r.levels.last().value - ref.history.last().value)
        println("GEGENPROBE Betrieb: ${r.rides.size} Fahrten in 12 Monaten, ${used.size} gewertet, ${calls.size} Streams, ${rawCalls.size} ungekappt, " +
            "größte Abweichung je Fahrt $gap, letzter Stand $last; nicht gewertet: " +
            r.rides.filter { it.status != Vo2maxStatus.USED }.groupingBy { it.status }.eachCount())
        assertTrue("je Fahrt $gap", gap <= 0.1)
        assertTrue("letzter Stand $last", last <= 0.1)
    }
}
