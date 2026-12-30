package app.strap.integrations

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import app.strap.api.ApiException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToLong

/** How exactly Ridge may know where the phone is (D52): each has its own Android permission. */
enum class Precision(val label: String, val permission: String, val step: Double, private val what: String, private val km: String, private val miles: String) {
    APPROXIMATE("Approximate", Manifest.permission.ACCESS_COARSE_LOCATION, 0.1, "City-level", "10 km", "6 miles"),
    PRECISE("Precise", Manifest.permission.ACCESS_FINE_LOCATION, 0.01, "Your exact location", "1 km", "half a mile");

    fun detail(imperial: Boolean): String = "$what; rounded to about ${if (imperial) miles else km} before it leaves the phone"
}

data class WeatherSettings(val on: Boolean = false, val precision: Precision = Precision.APPROXIMATE)

/** The weather where the phone was, as Open-Meteo gave it. */
data class WeatherNow(val place: String?, val tempC: Double, val code: Int, val isDay: Boolean, val highC: Double, val lowC: Double, val at: Instant) {
    val kind: WeatherKind get() = WeatherKind.of(code, isDay)
}

/** What the backdrop draws, from the WMO weather code. */
enum class WeatherKind(val words: String) {
    CLEAR("Clear"), CLEAR_NIGHT("Clear"), CLOUDY("Cloudy"), FOG("Fog"), DRIZZLE("Drizzle"), RAIN("Rain"), SNOW("Snow"), STORM("Thunderstorm");

    companion object {
        fun of(code: Int, isDay: Boolean): WeatherKind = when (code) {
            0, 1 -> if (isDay) CLEAR else CLEAR_NIGHT
            2, 3 -> CLOUDY
            45, 48 -> FOG
            in 51..57 -> DRIZZLE
            in 61..67, in 80..82 -> RAIN
            in 71..77, 85, 86 -> SNOW
            in 95..99 -> STORM
            else -> CLOUDY
        }
    }
}

/**
 * Today's weather and place (D52). Off until the owner turns it on and grants the location
 * permission for the precision they chose. The location is rounded before it is sent to
 * Open-Meteo (no account, no key); the place name comes from the phone's own geocoder, or,
 * on a phone without one, from OpenStreetMap's Nominatim at the same rounded spot. Only
 * the latest result is kept, and nothing of it reaches the backup server.
 */
class Weather(private val context: Context) {
    private val prefs = context.getSharedPreferences("weather", Context.MODE_PRIVATE)
    private val _now = MutableStateFlow(readNow())
    val now: StateFlow<WeatherNow?> = _now.asStateFlow()
    private val _settings = MutableStateFlow(readSettings())
    val settingsFlow: StateFlow<WeatherSettings> = _settings.asStateFlow()
    private val lock = Mutex()

    fun settings(): WeatherSettings = _settings.value

    fun save(s: WeatherSettings) {
        prefs.edit().putBoolean("on", s.on).putString("precision", s.precision.name).apply()
        _settings.value = s
        if (!s.on) {
            prefs.edit().remove("now").remove("spot").apply()
            _now.value = null
        }
    }

    fun granted(p: Precision): Boolean = context.checkSelfPermission(p.permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Fetches again when on, permitted, and the last result is older than [MAX_AGE] (or [force]).
     * Null when done or nothing to do, else why not.
     */
    suspend fun refresh(force: Boolean = false): String? = lock.withLock {
        val s = settings()
        if (!s.on) return null
        if (!granted(s.precision)) return "Location permission is off."
        val last = _now.value
        if (!force && last != null && Duration.between(last.at, Instant.now()) < MAX_AGE) return null
        val loc = location() ?: return "The phone doesn't know where it is just now."
        val lat = round(loc.latitude, s.precision.step)
        val lon = round(loc.longitude, s.precision.step)
        try {
            val reply = call("Open-Meteo", "GET",
                "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code,is_day" +
                    "&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=1", null)
            if (reply.code !in 200..299) return "Open-Meteo answered ${reply.code}."
            val root = Json.parseToJsonElement(reply.body).jsonObject
            val cur = root.getValue("current").jsonObject
            val daily = root.getValue("daily").jsonObject
            val w = WeatherNow(
                placeFor(lat, lon),
                cur.getValue("temperature_2m").jsonPrimitive.double,
                cur.getValue("weather_code").jsonPrimitive.int,
                cur.getValue("is_day").jsonPrimitive.int == 1,
                daily.getValue("temperature_2m_max").jsonArray[0].jsonPrimitive.double,
                daily.getValue("temperature_2m_min").jsonArray[0].jsonPrimitive.double,
                Instant.now(),
            )
            _now.value = w
            writeNow(w)
            null
        } catch (e: ApiException) {
            e.message
        } catch (e: RuntimeException) {
            "Open-Meteo's answer could not be read."
        }
    }

    /** The phone's current location from the best provider it has, else its last known; within 15 s. */
    @SuppressLint("MissingPermission")
    private suspend fun location(): Location? {
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val providers = listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        for (p in providers) {
            val l = withTimeoutOrNull(15_000) {
                suspendCancellableCoroutine { cont ->
                    val cancel = android.os.CancellationSignal()
                    cont.invokeOnCancellation { cancel.cancel() }
                    lm.getCurrentLocation(p, cancel, context.mainExecutor) { cont.resume(it) }
                }
            }
            if (l != null) return l
        }
        return providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    }

    /**
     * The place at the rounded [lat], [lon]: the last name while the rounded spot is the same,
     * else the phone's geocoder, else OpenStreetMap's Nominatim (D52) for a phone without one.
     */
    private suspend fun placeFor(lat: String, lon: String): String? {
        val spot = "$lat,$lon"
        if (prefs.getString("spot", null) == spot) _now.value?.place?.let { return it }
        val name = place(lat.toDouble(), lon.toDouble()) ?: nominatim(lat, lon)
        prefs.edit().putString("spot", spot).apply()
        return name
    }

    /** Nominatim's town for the rounded spot; null when it cannot say. A generic app name, nothing about the owner. */
    private suspend fun nominatim(lat: String, lon: String): String? = withContext(Dispatchers.IO) {
        val lang = Locale.getDefault().toLanguageTag()
        val conn = java.net.URL("https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=10&lat=$lat&lon=$lon&accept-language=$lang")
            .openConnection() as java.net.HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", "Ridge (open-source Helio Strap app)")
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode != 200) return@withContext null
            val a = Json.parseToJsonElement(conn.inputStream.bufferedReader().use { it.readText() }).jsonObject["address"]?.jsonObject ?: return@withContext null
            listOf("city", "town", "village", "municipality", "county", "state")
                .firstNotNullOfOrNull { k -> a[k]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } }
        } catch (e: java.io.IOException) {
            null
        } catch (e: RuntimeException) {
            null
        } finally {
            conn.disconnect()
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun place(lat: Double, lon: Double): String? = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext null
        val g = Geocoder(context, Locale.getDefault())
        val address = if (Build.VERSION.SDK_INT >= 33) {
            withTimeoutOrNull(10_000) {
                suspendCancellableCoroutine { cont ->
                    g.getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                        override fun onGeocode(a: MutableList<android.location.Address>) = cont.resume(a.firstOrNull())
                        override fun onError(message: String?) = cont.resume(null)
                    })
                }
            }
        } else {
            runCatching { g.getFromLocation(lat, lon, 1)?.firstOrNull() }.getOrNull()
        }
        address?.let { it.locality ?: it.subLocality ?: it.subAdminArea ?: it.adminArea ?: it.countryName }
    }

    private fun readSettings() = WeatherSettings(
        prefs.getBoolean("on", false),
        prefs.getString("precision", null)?.let { n -> Precision.entries.firstOrNull { it.name == n } } ?: Precision.APPROXIMATE,
    )

    private fun readNow(): WeatherNow? = prefs.getString("now", null)?.split('|')?.takeIf { it.size == 7 }?.let { p ->
        runCatching {
            WeatherNow(p[0].ifEmpty { null }, p[1].toDouble(), p[2].toInt(), p[3] == "1", p[4].toDouble(), p[5].toDouble(), Instant.ofEpochMilli(p[6].toLong()))
        }.getOrNull()
    }

    private fun writeNow(w: WeatherNow) {
        prefs.edit().putString("now", listOf(w.place.orEmpty().replace("|", " "), w.tempC, w.code, if (w.isDay) 1 else 0, w.highC, w.lowC, w.at.toEpochMilli())
            .joinToString("|")).apply()
    }

    companion object {
        val MAX_AGE: Duration = Duration.ofMinutes(30)

        /** [x] to the nearest [step] degrees, as a plain decimal. */
        internal fun round(x: Double, step: Double): String {
            val n = (x / step).roundToLong()
            val digits = if (step >= 0.1) 1 else 2
            return "%.${digits}f".format(Locale.ROOT, n * step)
        }
    }
}
