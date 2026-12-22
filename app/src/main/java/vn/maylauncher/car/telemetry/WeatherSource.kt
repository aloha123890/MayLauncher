package vn.maylauncher.car.telemetry

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import vn.maylauncher.car.R
import vn.maylauncher.car.core.LauncherPrefs
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class WeatherNow(
    val place: String, val temp: Int, val feels: Int, val humidity: Int,
    val high: Int, val low: Int, val code: Int
) {
    val text: String
        get() = when (code) {
            0 -> "Trời quang"
            1, 2 -> "Ít mây"
            3 -> "Nhiều mây"
            45, 48 -> "Sương mù"
            in 51..57 -> "Mưa phùn"
            in 61..67, in 80..82 -> "Mưa"
            in 71..77, 85, 86 -> "Tuyết"
            in 95..99 -> "Dông"
            else -> ""
        }
    val icon: Int
        get() = when (code) {
            0 -> R.drawable.wx_sun
            1, 2 -> R.drawable.wx_partly
            in 51..67, in 80..82 -> R.drawable.wx_rain
            in 95..99 -> R.drawable.wx_storm
            else -> R.drawable.wx_cloud
        }
}

class WeatherPlace(val lat: Double, val lon: Double, val name: String)

/**
 * Thời tiết từ Open-Meteo (gói miễn phí chỉ cho mục đích phi thương mại; bán launcher thì cần gói trả phí).
 * Toạ độ làm tròn 2 số lẻ (khoảng 1 km) trước khi gửi đi.
 */
class WeatherSource(private val app: Context, private val prefs: LauncherPrefs) {

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    }

    /** null: chưa biết đang ở đâu hoặc không có mạng và chưa từng tải được. */
    suspend fun load(): WeatherNow? = withContext(Dispatchers.IO) {
        val place = chosenPlace() ?: lastLocation()
        val key = place?.let { round(it.lat) + "," + round(it.lon) }.orEmpty()
        val cached = runCatching { parse(JSONObject(prefs.weatherCache)) }.getOrNull()
        val fresh = System.currentTimeMillis() - prefs.weatherAt in 0..REFRESH_MS
        if (cached != null && (place == null || fresh && prefs.weatherKey == key)) return@withContext cached
        if (place == null) return@withContext null
        val url = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", round(place.lat))
            .addQueryParameter("longitude", round(place.lon))
            .addQueryParameter("current", "temperature_2m,apparent_temperature,relative_humidity_2m,weather_code")
            .addQueryParameter("daily", "temperature_2m_max,temperature_2m_min")
            .addQueryParameter("forecast_days", "1")
            .addQueryParameter("timezone", "auto")
            .build()
        val result = runCatching {
            val json = JSONObject(get(url.toString())).put("place", place.name)
            val now = parse(json)
            prefs.weatherCache = json.toString()
            prefs.weatherKey = key
            prefs.weatherAt = System.currentTimeMillis()
            now
        }.getOrNull()
        result ?: cached
    }

    suspend fun search(query: String): List<WeatherPlace> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://geocoding-api.open-meteo.com/v1/search".toHttpUrl().newBuilder()
                .addQueryParameter("name", query)
                .addQueryParameter("count", "8")
                .addQueryParameter("language", "vi")
                .build()
            val list = JSONObject(get(url.toString())).optJSONArray("results")
            List(list?.length() ?: 0) { i ->
                val o = list!!.getJSONObject(i)
                val area = listOf(o.optString("name"), o.optString("admin1"), o.optString("country"))
                    .filter { it.isNotBlank() }.distinct().joinToString(", ")
                WeatherPlace(o.getDouble("latitude"), o.getDouble("longitude"), area)
            }
        }.getOrDefault(emptyList())
    }

    fun choose(place: WeatherPlace?) {
        prefs.weatherPlace = if (place == null) "" else "${place.lat};${place.lon};${place.name}"
        prefs.weatherAt = 0L
    }

    private fun chosenPlace(): WeatherPlace? {
        val parts = prefs.weatherPlace.split(";", limit = 3)
        if (parts.size < 3) return null
        val lat = parts[0].toDoubleOrNull() ?: return null
        val lon = parts[1].toDoubleOrNull() ?: return null
        return WeatherPlace(lat, lon, parts[2].substringBefore(","))
    }

    @SuppressLint("MissingPermission")
    private fun lastLocation(): WeatherPlace? = runCatching {
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm.allProviders.mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }
            ?.let { WeatherPlace(it.latitude, it.longitude, "Vị trí hiện tại") }
    }.getOrNull()

    private fun parse(o: JSONObject): WeatherNow {
        val c = o.getJSONObject("current")
        val d = o.getJSONObject("daily")
        return WeatherNow(
            o.optString("place"),
            c.getDouble("temperature_2m").roundToInt(),
            c.getDouble("apparent_temperature").roundToInt(),
            c.getDouble("relative_humidity_2m").roundToInt(),
            d.getJSONArray("temperature_2m_max").getDouble(0).roundToInt(),
            d.getJSONArray("temperature_2m_min").getDouble(0).roundToInt(),
            c.getInt("weather_code")
        )
    }

    private fun get(url: String): String =
        client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code}" }
            resp.body?.string().orEmpty()
        }

    private fun round(v: Double): String = String.format(Locale.US, "%.2f", v)

    private companion object {
        const val REFRESH_MS = 30 * 60 * 1000L
    }
}
