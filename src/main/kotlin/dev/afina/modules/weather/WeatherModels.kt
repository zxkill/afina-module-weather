package dev.afina.modules.weather

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.serialization.json.JsonObject

internal const val DEFAULT_CITY = "Магнитогорск"
internal const val MAX_FORECAST_DAYS = 16

internal enum class DayPart(val label: String, val hour: Int) {
    MORNING("утром", 9),
    DAY("днём", 15),
    EVENING("вечером", 20),
    NIGHT("ночью", 23),
}

internal enum class RangeKind {
    DAYS, WEEKEND, WEEK, NEXT_WEEK, THIS_WEEK
}

/** A normalized weather period parsed from the tool argument or the raw request. */
internal sealed interface WeatherPeriod {
    data object Now : WeatherPeriod
    data class Day(val offset: Int) : WeatherPeriod
    data class PartOfDay(val offset: Int, val part: DayPart) : WeatherPeriod
    data class Range(
        val startOffset: Int,
        val days: Int,
        val kind: RangeKind = RangeKind.DAYS,
    ) : WeatherPeriod
}

internal data class Place(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val country: String? = null,
    val admin1: String? = null,
)

internal data class CurrentWeather(
    val time: String?,
    val temperature: Int,
    val feelsLike: Int?,
    val weatherCode: Int?,
    val condition: String,
    val windMs: Int?,
    val windDirectionDeg: Int?,
    val humidity: Int?,
    val pressureHpa: Double?,
    val cloudCover: Int?,
    val precipitationMm: Double?,
    val isDay: Boolean?,
)

internal data class HourlyPoint(
    val time: LocalDateTime,
    val temperature: Int?,
    val feelsLike: Int?,
    val precipitationChance: Int?,
    val weatherCode: Int?,
    val condition: String?,
    val windMs: Int?,
)

internal data class DailyWeather(
    val date: LocalDate,
    val weatherCode: Int?,
    val condition: String,
    val minTemp: Int?,
    val maxTemp: Int?,
    val feelsMin: Int?,
    val feelsMax: Int?,
    val precipitationChance: Int?,
    val precipitationSumMm: Double?,
    val windMaxMs: Int?,
    val windGustMaxMs: Int?,
    val windDirectionDeg: Int?,
    val uvIndexMax: Double?,
    val sunrise: String?,
    val sunset: String?,
)

internal data class ForecastBundle(
    val place: Place,
    val timezone: String,
    val current: CurrentWeather,
    val hourly: List<HourlyPoint>,
    val daily: List<DailyWeather>,
    val fetchedAt: Long,
)

internal data class WeatherReport(
    val text: String,
    val displayText: String,
    val modelText: String,
    val data: JsonObject,
)

internal class CityNotFoundException(val query: String) : Exception("city not found: $query")

internal class WeatherPeriodException(val code: String, message: String) : Exception(message)

/**
 * Parses human weather periods without asking the model to compute dates:
 * now/today/tomorrow/day after tomorrow, weekdays, dates, weekends, weeks,
 * "через N дней", "на N дней", parts of day and combined today+tomorrow.
 */
internal object WeatherPeriodParser {
    private val numberWords = mapOf(
        "один" to 1, "одну" to 1, "одна" to 1, "два" to 2, "две" to 2, "пару" to 2,
        "три" to 3, "четыре" to 4, "пять" to 5, "шесть" to 6, "семь" to 7,
        "восемь" to 8, "девять" to 9, "десять" to 10, "одиннадцать" to 11,
        "двенадцать" to 12, "тринадцать" to 13, "четырнадцать" to 14,
        "пятнадцать" to 15, "шестнадцать" to 16, "двадцать" to 20,
        "тридцать" to 30,
    )
    private const val DAY_UNIT = "(?:день|дня|дней|дн\\.?|days?|day)"
    private const val MONTH_PATTERN =
        "(январ[а-я]*|феврал[а-я]*|март[а-я]*|апрел[а-я]*|ма[йяе][а-я]*|июн[а-я]*|июл[а-я]*|август[а-я]*|сентябр[а-я]*|октябр[а-я]*|ноябр[а-я]*|декабр[а-я]*)"

    fun parse(raw: String, today: LocalDate): WeatherPeriod? {
        val text = normalize(raw)
        if (text.isEmpty()) return WeatherPeriod.Now
        val words = text.split(Regex("[^a-zа-я0-9]+")).filter { it.isNotEmpty() }

        if (words.any { it == "сейчас" || it == "now" || it == "current" || it.startsWith("текущ") }) {
            return WeatherPeriod.Now
        }

        val hasAfterTomorrow = words.any { it == "послезавтра" || it.startsWith("послезавтрашн") } ||
            text.contains("day after tomorrow")
        val hasTomorrow = words.any { it == "завтра" || it.startsWith("завтрашн") } ||
            (text.contains("tomorrow") && !text.contains("day after tomorrow"))
        val hasToday = words.any { it == "сегодня" || it.startsWith("сегодняшн") || it == "today" }

        val dateOffset = parseDateOffset(text, today)
        val weekdayOffset = parseWeekdayOffset(words, today)
        val part = partOfDay(words)
        if (part != null) {
            val offset = when {
                hasAfterTomorrow -> 2
                hasTomorrow -> 1
                weekdayOffset != null -> weekdayOffset
                dateOffset != null -> dateOffset
                else -> 0
            }
            return WeatherPeriod.PartOfDay(offset, part)
        }

        if (dateOffset != null) return WeatherPeriod.Day(dateOffset)

        // Combined ranges are checked before single day keywords.
        if (hasToday && hasAfterTomorrow) return WeatherPeriod.Range(0, 3, RangeKind.DAYS)
        if (hasToday && hasTomorrow) return WeatherPeriod.Range(0, 2, RangeKind.DAYS)
        if (hasTomorrow && hasAfterTomorrow) return WeatherPeriod.Range(1, 2, RangeKind.DAYS)

        // "через 5 дней" is a single day, not a range.
        Regex("(?:через|in)\\s+([a-zа-я0-9]+)\\s*$DAY_UNIT").find(text)?.let { match ->
            parseCount(match.groupValues[1])?.let { return WeatherPeriod.Day(it) }
        }
        Regex("(?:через|in)\\s+(?:([a-zа-я0-9]+)\\s+)?месяц[а-я]*").find(text)?.let { match ->
            val count = match.groupValues[1].takeIf { it.isNotEmpty() }?.let { parseCount(it) } ?: 1
            return WeatherPeriod.Day(count * 30)
        }

        if (words.any { it.startsWith("выходн") } || text.contains("weekend") || text.contains("уикенд")) {
            val dow = today.dayOfWeek.value
            val next = words.any { it.startsWith("следующ") || it == "next" }
            return when {
                next -> {
                    val offset = when {
                        dow <= 5 -> 6 - dow
                        dow == 6 -> 7
                        else -> 6
                    }
                    WeatherPeriod.Range(offset, 2, RangeKind.WEEKEND)
                }
                dow == 6 -> WeatherPeriod.Range(0, 2, RangeKind.WEEKEND)
                dow == 7 -> WeatherPeriod.Range(0, 1, RangeKind.WEEKEND)
                else -> WeatherPeriod.Range(6 - dow, 2, RangeKind.WEEKEND)
            }
        }

        // "на две недели" / "на 2 недели".
        Regex("([a-zа-я0-9]+)\\s*недел[а-я]*").find(text)?.let { match ->
            parseCount(match.groupValues[1])?.let { count ->
                return WeatherPeriod.Range(0, count * 7, RangeKind.DAYS)
            }
        }
        if (words.any { it.startsWith("недел") } || text.contains("week")) {
            val next = words.any { it.startsWith("следующ") || it == "next" }
            val current = words.any { it == "этой" || it == "текущей" || it == "this" }
            val dow = today.dayOfWeek.value
            return when {
                next -> {
                    val offset = (8 - dow) % 7
                    WeatherPeriod.Range(if (offset == 0) 7 else offset, 7, RangeKind.NEXT_WEEK)
                }
                current -> WeatherPeriod.Range(0, 8 - dow, RangeKind.THIS_WEEK)
                else -> WeatherPeriod.Range(0, 7, RangeKind.WEEK)
            }
        }

        if (Regex("(?:^|\\s)на\\s+день(?:\\s|$)").containsMatchIn(text)) return WeatherPeriod.Day(0)
        if (words.any { it.startsWith("месяц") }) return WeatherPeriod.Range(0, 30, RangeKind.DAYS)
        Regex("(?<![a-zа-я0-9])(\\d{1,3})\\s*d(?![a-zа-я])").find(text)?.let { match ->
            match.groupValues[1].toIntOrNull()?.let { count ->
                return if (count <= 1) WeatherPeriod.Day(0) else WeatherPeriod.Range(0, count, RangeKind.DAYS)
            }
        }
        Regex("([a-zа-я0-9]+)\\s*$DAY_UNIT(?![а-яa-z])").find(text)?.let { match ->
            parseCount(match.groupValues[1])?.let { count ->
                return if (count == 1) WeatherPeriod.Day(0)
                else WeatherPeriod.Range(0, count, RangeKind.DAYS)
            }
        }

        return when {
            hasAfterTomorrow -> WeatherPeriod.Day(2)
            hasTomorrow -> WeatherPeriod.Day(1)
            hasToday -> WeatherPeriod.Day(0)
            weekdayOffset != null -> WeatherPeriod.Day(weekdayOffset)
            else -> null
        }
    }

    private fun normalize(raw: String): String = raw.lowercase(Locale("ru", "RU"))
        .replace('ё', 'е')
        .replace(Regex("[«»\"“”„']"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim('.', '!', '?', ',', ';', ':')

    private fun parseCount(token: String): Int? = token.toIntOrNull() ?: numberWords[token]

    private fun partOfDay(words: List<String>): DayPart? = when {
        words.any {
            it == "утром" || it == "утро" || it == "утра" || it.startsWith("утренн") ||
                it == "morning"
        } -> DayPart.MORNING
        words.any { it == "днем" || it.startsWith("дневн") || it == "daytime" } -> DayPart.DAY
        words.any {
            it == "вечером" || it == "вечер" || it == "вечера" || it.startsWith("вечерн") ||
                it == "evening"
        } -> DayPart.EVENING
        words.any {
            it == "ночью" || it == "ночь" || it == "ночи" || it.startsWith("ночн") ||
                it == "night"
        } -> DayPart.NIGHT
        else -> null
    }

    private fun parseWeekdayOffset(words: List<String>, today: LocalDate): Int? {
        val target = words.firstNotNullOfOrNull { word ->
            when {
                word == "пн" || word.startsWith("понедельник") || word == "monday" || word == "mon" ->
                    DayOfWeek.MONDAY
                word == "вт" || word.startsWith("вторник") || word == "tuesday" || word == "tue" ->
                    DayOfWeek.TUESDAY
                word == "ср" || word.startsWith("сред") || word == "wednesday" || word == "wed" ->
                    DayOfWeek.WEDNESDAY
                word == "чт" || word.startsWith("четверг") || word == "thursday" || word == "thu" ->
                    DayOfWeek.THURSDAY
                word == "пт" || word.startsWith("пятниц") || word == "friday" || word == "fri" ->
                    DayOfWeek.FRIDAY
                word == "сб" || word.startsWith("суббот") || word == "saturday" || word == "sat" ->
                    DayOfWeek.SATURDAY
                word == "вс" || word.startsWith("воскресен") || word == "sunday" || word == "sun" ->
                    DayOfWeek.SUNDAY
                else -> null
            }
        } ?: return null
        var offset = (target.value - today.dayOfWeek.value + 7) % 7
        if (offset == 0 && words.any { it.startsWith("следующ") || it == "next" }) offset = 7
        return offset
    }

    private fun parseDateOffset(text: String, today: LocalDate): Int? {
        val date = parseDate(text, today) ?: return null
        return ChronoUnit.DAYS.between(today, date).toInt()
    }

    private fun parseDate(text: String, today: LocalDate): LocalDate? {
        Regex("(?<!\\d)(\\d{4})-(\\d{1,2})-(\\d{1,2})(?!\\d)").find(text)?.let { match ->
            val year = match.groupValues[1].toIntOrNull() ?: return null
            val month = match.groupValues[2].toIntOrNull() ?: return null
            val day = match.groupValues[3].toIntOrNull() ?: return null
            return runCatching { LocalDate.of(year, month, day) }.getOrNull()
        }
        Regex("(?<!\\d)(\\d{1,2})\\.(\\d{1,2})(?:\\.(\\d{2,4}))?(?!\\d)").find(text)?.let { match ->
            val day = match.groupValues[1].toIntOrNull() ?: return null
            val month = match.groupValues[2].toIntOrNull() ?: return null
            val rawYear = match.groupValues[3].toIntOrNull()
            val explicitYear = rawYear?.let { if (it < 100) it + 2000 else it }
            var date = runCatching {
                LocalDate.of(explicitYear ?: today.year, month, day)
            }.getOrNull() ?: return null
            if (explicitYear == null && date.isBefore(today)) {
                date = runCatching { LocalDate.of(date.year + 1, month, day) }.getOrNull() ?: return null
            }
            return date
        }
        Regex("(?<!\\d)(\\d{1,2})\\s+$MONTH_PATTERN(?:\\s+(\\d{4}))?").find(text)?.let { match ->
            val day = match.groupValues[1].toIntOrNull() ?: return null
            val month = monthOf(match.groupValues[2]) ?: return null
            val explicitYear = match.groupValues[3].toIntOrNull()
            var date = runCatching {
                LocalDate.of(explicitYear ?: today.year, month, day)
            }.getOrNull() ?: return null
            if (explicitYear == null && date.isBefore(today)) {
                date = runCatching { LocalDate.of(date.year + 1, month, day) }.getOrNull() ?: return null
            }
            return date
        }
        return null
    }

    private fun monthOf(word: String): Int? = when {
        word.startsWith("январ") -> 1
        word.startsWith("феврал") -> 2
        word.startsWith("март") -> 3
        word.startsWith("апрел") -> 4
        word.startsWith("май") || word.startsWith("мая") || word.startsWith("мае") ||
            word.startsWith("маю") -> 5
        word.startsWith("июн") -> 6
        word.startsWith("июл") -> 7
        word.startsWith("август") -> 8
        word.startsWith("сентябр") -> 9
        word.startsWith("октябр") -> 10
        word.startsWith("ноябр") -> 11
        word.startsWith("декабр") -> 12
        else -> null
    }
}
