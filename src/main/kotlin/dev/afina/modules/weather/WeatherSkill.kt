package dev.afina.modules.weather

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Open-Meteo client owned by the weather module. It stores a 10-minute cache
 * per requested city and returns the last known forecast if a refresh fails.
 * Network transport is injectable so tests never touch the real API.
 */
internal class WeatherSkill(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val fetchJson: (String) -> JsonElement = ::httpJson,
) {
    private data class CachedBundle(val at: Long, val bundle: ForecastBundle)

    private val cache = ConcurrentHashMap<String, CachedBundle>()
    private val placeCache = ConcurrentHashMap<String, Place>()

    private val placeAliases = mapOf(
        "питер" to "Санкт-Петербург",
        "спб" to "Санкт-Петербург",
        "петербург" to "Санкт-Петербург",
        "санкт петербург" to "Санкт-Петербург",
        "st petersburg" to "Санкт-Петербург",
        "saint petersburg" to "Санкт-Петербург",
        "spb" to "Санкт-Петербург",
        "мск" to "Москва",
        "moscow" to "Москва",
        "екб" to "Екатеринбург",
        "yekaterinburg" to "Екатеринбург",
        "нск" to "Новосибирск",
        "novosibirsk" to "Новосибирск",
        "нн" to "Нижний Новгород",
        "нижнем новгороде" to "Нижний Новгород",
        "великом новгороде" to "Великий Новгород",
        "рнд" to "Ростов-на-Дону",
        "ростове-на-дону" to "Ростов-на-Дону",
        "ростове на дону" to "Ростов-на-Дону",
        "набережных челнах" to "Набережные Челны",
        "крд" to "Краснодар",
        "kazan" to "Казань",
        "sochi" to "Сочи",
    )

    suspend fun report(city: String, period: WeatherPeriod, zone: ZoneId): WeatherReport =
        withContext(Dispatchers.IO) {
            val bundle = bundle(city)
            val today = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()
            WeatherReportBuilder.build(bundle, period, today)
        }

    suspend fun widgetData(city: String, hours: Int, zone: ZoneId): WidgetWeather =
        withContext(Dispatchers.IO) {
            val bundle = bundle(city)
            val now = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDateTime()
            val today = now.toLocalDate()
            val start = now.withMinute(0).withSecond(0).withNano(0)
            val dailyByDate = bundle.daily.associateBy { it.date }
            val todayDay = dailyByDate[today] ?: bundle.daily.firstOrNull()
            val tomorrowDay = dailyByDate[today.plusDays(1)] ?: bundle.daily.getOrNull(1)
            val hourly = (0 until hours.coerceIn(1, 24)).mapNotNull { offset ->
                val target = start.plusHours(offset.toLong())
                bundle.hourly.firstOrNull { it.time == target }
                    ?: bundle.hourly
                        .filter { it.time.toLocalDate() == target.toLocalDate() && it.temperature != null }
                        .minByOrNull { kotlin.math.abs(it.time.hour - target.hour) }
            }
            WidgetWeather(
                place = bundle.place,
                timezone = bundle.timezone,
                current = bundle.current,
                today = todayDay,
                tomorrow = tomorrowDay,
                hours = hourly,
                fetchedAt = bundle.fetchedAt,
            )
        }

    private fun bundle(city: String): ForecastBundle {
        val clean = cleanCity(city).ifBlank { DEFAULT_CITY }
        val key = clean.lowercase(Locale("ru", "RU"))
        val now = clock()
        val cached = cache[key]
        if (cached != null && now - cached.at < CACHE_TTL_MS) return cached.bundle
        return try {
            val place = resolvePlace(clean)
            val fresh = fetchForecast(place, now)
            cache[key] = CachedBundle(now, fresh)
            fresh
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            cached?.bundle ?: throw e
        }
    }

    private fun resolvePlace(raw: String): Place {
        val clean = cleanCity(raw)
        if (clean.isBlank()) throw CityNotFoundException(raw)
        if (clean.contains("магнитогорск", ignoreCase = true)) return HOME_PLACE
        val key = clean.lowercase(Locale("ru", "RU"))
        placeCache[key]?.let { return it }

        val candidates = linkedMapOf<String, String>()
        fun add(value: String) {
            val v = value.trim()
            if (v.isNotEmpty()) candidates.putIfAbsent(v.lowercase(Locale("ru", "RU")), v)
        }
        placeAliases[key]?.let { add(it) }
        add(clean)
        add(clean.substringBefore(',').trim())
        cityVariants(clean).forEach { add(it) }

        for (candidate in candidates.values.take(8)) {
            val candidateKey = candidate.lowercase(Locale("ru", "RU"))
            placeCache[candidateKey]?.let { found ->
                placeCache[key] = found
                return found
            }
            val found = searchPlace(candidate) ?: continue
            placeCache[key] = found
            placeCache[candidateKey] = found
            placeCache[found.name.lowercase(Locale("ru", "RU"))] = found
            return found
        }
        throw CityNotFoundException(clean)
    }

    private fun cleanCity(raw: String): String {
        var text = raw.trim().trim('«', '»', '"', '\'')
        text = text.replace(Regex("\\s+"), " ").trim()
        text = text.replace(
            Regex("^(?:в|во|из|на|по|к|ко|о|об|обо|у|для|до|от)\\s+", RegexOption.IGNORE_CASE),
            "",
        ).trim()
        return text.trimEnd('.', '!', '?', ',', ';', ':')
    }

    private fun cityVariants(clean: String): List<String> {
        val out = linkedMapOf<String, String>()
        fun add(value: String) {
            val v = value.trim()
            if (v.isNotEmpty()) out.putIfAbsent(v.lowercase(Locale("ru", "RU")), v)
        }
        val bases = listOf(clean, clean.substringBefore(',').trim()).distinct()
        for (base in bases) {
            val low = base.lowercase(Locale("ru", "RU"))
            when {
                low.endsWith("е") -> {
                    val stem = base.dropLast(1)
                    add(stem + "а")
                    add(stem + "я")
                    add(stem)
                }
                low.endsWith("и") -> {
                    val stem = base.dropLast(1)
                    add(stem + "ь")
                    add(stem + "я")
                    add(stem + "а")
                }
                low.endsWith("ы") || low.endsWith("у") -> add(base.dropLast(1) + "а")
                low.endsWith("ой") -> add(base.dropLast(2) + "а")
            }
        }
        return out.values.toList()
    }

    private fun searchPlace(name: String): Place? {
        val encoded = URLEncoder.encode(name, "UTF-8")
        val root = fetchJson(
            "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=ru&format=json",
        ).jsonObject
        val first = (root["results"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val placeName = first.stringOrNull("name") ?: name
        val latitude = first.doubleOrNull("latitude") ?: return null
        val longitude = first.doubleOrNull("longitude") ?: return null
        return Place(
            name = placeName,
            latitude = latitude,
            longitude = longitude,
            country = first.stringOrNull("country"),
            admin1 = first.stringOrNull("admin1"),
        )
    }

    private fun fetchForecast(place: Place, now: Long): ForecastBundle {
        val currentFields = "temperature_2m,relative_humidity_2m,apparent_temperature,is_day," +
            "precipitation,weather_code,cloud_cover,surface_pressure,wind_speed_10m,wind_direction_10m"
        val hourlyFields = "temperature_2m,apparent_temperature,precipitation_probability," +
            "precipitation,weather_code,wind_speed_10m"
        val dailyFields = "weather_code,temperature_2m_max,temperature_2m_min," +
            "apparent_temperature_max,apparent_temperature_min,sunrise,sunset,uv_index_max," +
            "precipitation_sum,precipitation_probability_max,wind_speed_10m_max," +
            "wind_gusts_10m_max,wind_direction_10m_dominant"
        val url = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=${place.latitude}&longitude=${place.longitude}" +
            "&current=$currentFields" +
            "&hourly=$hourlyFields" +
            "&daily=$dailyFields" +
            "&timezone=auto&forecast_days=$MAX_FORECAST_DAYS&wind_speed_unit=ms"
        val root = fetchJson(url).jsonObject
        val timezone = root.stringOrNull("timezone") ?: ZoneId.systemDefault().id

        val currentObj = root["current"] as? JsonObject ?: throw IllegalStateException("нет current")
        val temperature = currentObj.doubleOrNull("temperature_2m")?.roundToInt()
            ?: throw IllegalStateException("нет температуры")
        val currentCode = currentObj.intOrNull("weather_code")
        val current = CurrentWeather(
            time = currentObj.stringOrNull("time"),
            temperature = temperature,
            feelsLike = currentObj.doubleOrNull("apparent_temperature")?.roundToInt(),
            weatherCode = currentCode,
            condition = weatherText(currentCode),
            windMs = currentObj.doubleOrNull("wind_speed_10m")?.roundToInt(),
            windDirectionDeg = currentObj.doubleOrNull("wind_direction_10m")?.roundToInt(),
            humidity = currentObj.doubleOrNull("relative_humidity_2m")?.roundToInt(),
            pressureHpa = currentObj.doubleOrNull("surface_pressure"),
            cloudCover = currentObj.doubleOrNull("cloud_cover")?.roundToInt(),
            precipitationMm = currentObj.doubleOrNull("precipitation"),
            isDay = currentObj.booleanOrNull("is_day"),
        )

        val dailyObj = root["daily"] as? JsonObject ?: throw IllegalStateException("нет daily")
        val dailyTimes = dailyObj.stringList("time")
        val days = dailyTimes.mapIndexedNotNull { index, rawDate ->
            val date = runCatching { LocalDate.parse(rawDate) }.getOrNull() ?: return@mapIndexedNotNull null
            val code = dailyObj.intAt("weather_code", index)
            DailyWeather(
                date = date,
                weatherCode = code,
                condition = weatherText(code),
                minTemp = dailyObj.doubleAt("temperature_2m_min", index)?.roundToInt(),
                maxTemp = dailyObj.doubleAt("temperature_2m_max", index)?.roundToInt(),
                feelsMin = dailyObj.doubleAt("apparent_temperature_min", index)?.roundToInt(),
                feelsMax = dailyObj.doubleAt("apparent_temperature_max", index)?.roundToInt(),
                precipitationChance = dailyObj.doubleAt("precipitation_probability_max", index)?.roundToInt(),
                precipitationSumMm = dailyObj.doubleAt("precipitation_sum", index),
                windMaxMs = dailyObj.doubleAt("wind_speed_10m_max", index)?.roundToInt(),
                windGustMaxMs = dailyObj.doubleAt("wind_gusts_10m_max", index)?.roundToInt(),
                windDirectionDeg = dailyObj.doubleAt("wind_direction_10m_dominant", index)?.roundToInt(),
                uvIndexMax = dailyObj.doubleAt("uv_index_max", index),
                sunrise = dailyObj.stringAt("sunrise", index),
                sunset = dailyObj.stringAt("sunset", index),
            )
        }
        if (days.isEmpty()) throw IllegalStateException("нет прогноза по дням")

        val hourlyObj = root["hourly"] as? JsonObject
        val hourly = if (hourlyObj == null) emptyList() else {
            hourlyObj.stringList("time").mapIndexedNotNull { index, rawTime ->
                val time = runCatching { LocalDateTime.parse(rawTime) }.getOrNull()
                    ?: return@mapIndexedNotNull null
                val code = hourlyObj.intAt("weather_code", index)
                HourlyPoint(
                    time = time,
                    temperature = hourlyObj.doubleAt("temperature_2m", index)?.roundToInt(),
                    feelsLike = hourlyObj.doubleAt("apparent_temperature", index)?.roundToInt(),
                    precipitationChance = hourlyObj.doubleAt("precipitation_probability", index)?.roundToInt(),
                    precipitationMm = hourlyObj.doubleAt("precipitation", index),
                    weatherCode = code,
                    condition = code?.let { weatherText(it) },
                    windMs = hourlyObj.doubleAt("wind_speed_10m", index)?.roundToInt(),
                )
            }
        }

        return ForecastBundle(
            place = place,
            timezone = timezone,
            current = current,
            hourly = hourly,
            daily = days,
            fetchedAt = now,
        )
    }

    private fun JsonObject.stringOrNull(name: String): String? {
        val value = this[name] as? JsonPrimitive ?: return null
        if (value is JsonNull) return null
        return value.contentOrNull
    }

    private fun JsonObject.doubleOrNull(name: String): Double? =
        (this[name] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.doubleOrNull

    private fun JsonObject.intOrNull(name: String): Int? =
        (this[name] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.intOrNull

    private fun JsonObject.booleanOrNull(name: String): Boolean? =
        (this[name] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.booleanOrNull

    private fun JsonObject.stringList(name: String): List<String> =
        (this[name] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    private fun JsonObject.stringAt(name: String, index: Int): String? =
        (this[name] as? JsonArray)?.getOrNull(index)?.let { (it as? JsonPrimitive)?.contentOrNull }

    private fun JsonObject.doubleAt(name: String, index: Int): Double? =
        (this[name] as? JsonArray)?.getOrNull(index)?.let { (it as? JsonPrimitive)?.doubleOrNull }

    private fun JsonObject.intAt(name: String, index: Int): Int? =
        (this[name] as? JsonArray)?.getOrNull(index)?.let { (it as? JsonPrimitive)?.intOrNull }

    companion object {
        private const val CACHE_TTL_MS = 10 * 60_000L
        private val HOME_PLACE = Place(
            name = "Магнитогорск",
            latitude = 53.4186,
            longitude = 59.0472,
            country = "Россия",
            admin1 = "Челябинская область",
        )
    }
}

private fun httpJson(url: String): JsonElement {
    val conn = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
    conn.requestMethod = "GET"
    conn.connectTimeout = 5_000
    conn.readTimeout = 5_000
    conn.setRequestProperty("Accept", "application/json")
    conn.setRequestProperty("User-Agent", "AfinaPersonalAssistant/2.4")
    return try {
        val code = conn.responseCode
        if (code !in 200..299) throw IllegalStateException("HTTP $code")
        Json.parseToJsonElement(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
    } finally {
        runCatching { conn.disconnect() }
    }
}

internal fun weatherText(code: Int?): String = when (code) {
    0 -> "Ясно"
    1 -> "Преимущественно ясно"
    2 -> "Переменная облачность"
    3 -> "Пасмурно"
    45, 48 -> "Туман"
    51, 53, 55 -> "Морось"
    56, 57 -> "Ледяная морось"
    61 -> "Небольшой дождь"
    63 -> "Дождь"
    65 -> "Сильный дождь"
    66, 67 -> "Ледяной дождь"
    71 -> "Небольшой снег"
    73 -> "Снег"
    75 -> "Сильный снег"
    77 -> "Снежные зёрна"
    80 -> "Небольшие ливни"
    81 -> "Ливни"
    82 -> "Сильные ливни"
    85, 86 -> "Снежные ливни"
    95 -> "Гроза"
    96, 99 -> "Гроза с градом"
    else -> "Облачно"
}
