package com.readiness.app.data

import android.util.Base64
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Reiner HTTP-Zugriff auf die intervals.icu-API. Kennt keine Domänenlogik und keine
 * Konfiguration außer den Zugangsdaten.
 */
class IcuClient(private val credentials: () -> Pair<String, String>) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        /* Obergrenze für den GANZEN Aufruf. Connect- und Read-Timeout greifen nur bei
           Stillstand: eine tröpfelnde Antwort hielte sonst den Mutex des Repositories — und
           damit jeden anderen Lauf — beliebig lange. */
        .callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS)
        .build()

    private fun get(path: String): String {
        val (apiKey, _) = credentials()
        val auth = "Basic " + Base64.encodeToString("API_KEY:$apiKey".toByteArray(), Base64.NO_WRAP)
        val req = Request.Builder().url(BASE + path).header("Authorization", auth).build()
        /* Gedrosselt (429): eine kurze, vom Server genannte Wartezeit EINMAL abwarten. Längere
           Fristen oder ein zweites 429 gehen als Fehler nach oben — der Aufrufer bricht dann
           den Lauf ab, statt jede weitere Anfrage einzeln scheitern zu lassen. */
        for (attempt in 0..1) {
            val waitSeconds: Long = http.newCall(req).execute().use { res ->
                if (res.isSuccessful) return res.body?.string() ?: "null"
                val retryAfter = res.header("Retry-After")?.trim()?.toLongOrNull()
                if (res.code == 429 && attempt == 0 && retryAfter != null && retryAfter in 0..MAX_RETRY_AFTER_S) retryAfter
                else throw IcuException(res.code, "HTTP ${res.code} bei $path")
            }
            Thread.sleep((waitSeconds + 1) * 1000L)
        }
        throw IcuException(429, "HTTP 429 bei $path")
    }

    /**
     * Der EINZIGE schreibende Aufruf der App: subjektives Befinden eines Tages in die Wellness-Reihe.
     * Laut API-Beschreibung ändert `PUT …/wellness/{date}` nur die mitgeschickten Felder; Uhrenwerte
     * (HRV, Ruhepuls, Schlaf, `sleepQuality`) bleiben unberührt, weil sie nie im Körper stehen.
     */
    fun putWellness(date: String, fields: Map<String, Int>) {
        require(fields.isNotEmpty() && fields.keys.all { it in WRITABLE_WELLNESS }) { "nicht erlaubte Wellness-Felder" }
        val (apiKey, _) = credentials()
        val auth = "Basic " + Base64.encodeToString("API_KEY:$apiKey".toByteArray(), Base64.NO_WRAP)
        val body = JsonObject(fields.mapValues { JsonPrimitive(it.value) }).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val path = "/athlete/${athlete()}/wellness/$date"
        val req = Request.Builder().url(BASE + path).header("Authorization", auth).put(body).build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IcuException(res.code, "HTTP ${res.code} bei PUT $path")
        }
    }

    private fun athlete() = credentials().second

    fun wellness(oldest: String, newest: String): List<WellnessDto> =
        AppJson.decodeFromString(ListSerializer(WellnessDto.serializer()),
            get("/athlete/${athlete()}/wellness?oldest=$oldest&newest=$newest"))

    fun activities(oldest: String, newest: String, fields: String? = ActivityDto.FIELDS): List<ActivityDto> {
        val f = if (fields != null) "&fields=$fields" else ""
        return AppJson.decodeFromString(ListSerializer(ActivityDto.serializer()),
            get("/athlete/${athlete()}/activities?oldest=$oldest&newest=$newest$f"))
    }

    /** Aktivitäten mit Gewicht, HFmax und Herkunft — für die VO2max-Schätzung; ein Abruf je Zeitraum. */
    fun rides(oldest: String, newest: String): List<RideDto> =
        AppJson.decodeFromString(ListSerializer(RideDto.serializer()),
            get("/athlete/${athlete()}/activities?oldest=$oldest&newest=$newest&fields=${RideDto.FIELDS}"))

    /** Athletenprofil; wirft bei Fehlschlag wie jeder andere Abruf. */
    fun profile(): AthleteProfileDto =
        AppJson.decodeFromString(AthleteProfileDto.serializer(), get("/athlete/${athlete()}"))

    /** Geplante Einheiten im Zeitraum (nur lesend). */
    fun events(oldest: String, newest: String): List<EventDto> =
        AppJson.decodeFromString(ListSerializer(EventDto.serializer()),
            get("/athlete/${athlete()}/events?oldest=$oldest&newest=$newest&category=WORKOUT"))

    fun sportSettings(): List<SportSettingsDto> =
        AppLog.attempt("Sport-Einstellungen abrufen") {
            AppJson.decodeFromString(ListSerializer(SportSettingsDto.serializer()),
                get("/athlete/${athlete()}/sport-settings"))
        }.getOrDefault(emptyList())

    /** Roh-Streams inklusive Zeitachse — nötig, um die Abtastrate zu prüfen. Wirft bei unbekannter Antwortform. */
    fun streams(activityId: String, types: String = "watts,cadence,heartrate,time"): Map<String, List<Double?>> =
        StreamParser.parse(get("/activity/$activityId/streams.json?types=$types"))

    /**
     * Ungekappter Puls einer Aktivität. In `heartrate` ersetzt intervals.icu alles über der hinterlegten HFmax;
     * die Originalwerte stehen gesondert in `raw_heartrate`.
     */
    fun rawHeartRate(activityId: String): Map<String, List<Double?>> = streams(activityId, "time,raw_heartrate")

    companion object {
        const val BASE = "https://intervals.icu/api/v1"
        const val CALL_TIMEOUT_S = 60L
        /** Längste Wartezeit, die ein `Retry-After` innerhalb eines Aufrufs wert ist. */
        const val MAX_RETRY_AFTER_S = 10L
        /** Nur diese Felder schreibt die App jemals — die subjektiven Angaben des Nutzers. */
        val WRITABLE_WELLNESS = setOf("fatigue", "soreness", "stress", "mood", "motivation", "injury")
    }
}

/**
 * Auswertung der Streams-Antwort, ohne Netz prüfbar.
 *
 * Erkannte Formen: Array von `{type, data}` oder Objekt je Typ `{ "watts": {data: …} }`. Ein
 * erkanntes, aber LEERES Ergebnis (`[]`, `{}`, Einheit ohne Leistungsmesser) ist ein echtes
 * Ergebnis. Jede andere Form (`null`, Skalar, Fehlerobjekt, Element ohne Typ) wirft — das ist
 * ein Fehlschlag und darf nicht als „keine Kraftdaten" dauerhaft gespeichert werden.
 */
object StreamParser {
    fun parse(body: String): Map<String, List<Double?>> {
        val el = AppJson.parseToJsonElement(body)
        val out = HashMap<String, List<Double?>>()
        fun readData(o: JsonObject): List<Double?>? =
            (o["data"] as? JsonArray)?.map { it.jsonPrimitive.content.toDoubleOrNull() }
        when (el) {
            is JsonArray -> el.forEach { e ->
                val o = e as? JsonObject
                    ?: throw IllegalStateException("Stream-Antwort: Element ist kein Objekt")
                val t = (o["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IllegalStateException("Stream-Antwort: Element ohne Typ")
                readData(o)?.let { out[t] = it }
            }
            is JsonObject -> el.forEach { (k, v) ->
                val o = v as? JsonObject
                    ?: throw IllegalStateException("Stream-Antwort: Wert zu „$k“ ist kein Objekt")
                readData(o)?.let { out[k] = it }
            }
            else -> throw IllegalStateException("Stream-Antwort: unbekannte Form")
        }
        return out
    }
}

class IcuException(val code: Int, message: String) : RuntimeException(message) {
    /** Der Server drosselt: weitere Anfragen in diesem Lauf sind zwecklos. */
    val throttled: Boolean get() = code == 429
}
