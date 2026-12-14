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

internal enum class HourlyRangeKind {
    HOURS, HOURLY, TODAY, TOMORROW
}

internal enum class PrecipKind {
    RAIN, SNOW, ANY
}

internal enum class RainQuestion {
    YES_NO, TIMING, WHEN_END
}

internal enum class TrendDirection {
    WARM, COLD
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

    data class HourlyAt(val target: LocalDateTime) : WeatherPeriod
    data class HourlyRange(
        val start: LocalDateTime,
        val hours: Int,
        val kind: HourlyRangeKind = HourlyRangeKind.HOURS,
    ) : WeatherPeriod

    data class RainOutlook(
        val start: LocalDateTime,
        val hours: Int,
        val precipKind: PrecipKind,
        val question: RainQuestion,
    ) : WeatherPeriod

    data class TrendOutlook(
        val start: LocalDateTime,
        val hours: Int,
        val direction: TrendDirection,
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
    val precipitationMm: Double?,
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

internal data class WidgetWeather(
    val place: Place,
    val timezone: String,
    val current: CurrentWeather,
    val today: DailyWeather?,
    val tomorrow: DailyWeather?,
    val hours: List<HourlyPoint>,
    val fetchedAt: Long,
)

internal fun precipitationKindOf(code: Int?): PrecipKind? = when (code) {
    51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82, 95, 96, 99 -> PrecipKind.RAIN
    71, 73, 75, 77, 85, 86 -> PrecipKind.SNOW
    else -> null
}

internal fun isPrecipitationCode(code: Int?): Boolean = precipitationKindOf(code) != null

internal class CityNotFoundException(val query: String) : Exception("city not found: $query")

internal class WeatherPeriodException(val code: String, message: String) : Exception(message)

/**
 * Parses human weather periods without asking the model to compute dates:
 * now/today/tomorrow/day after tomorrow, weekdays, dates, weekends, weeks,
 * "через N дней", "на N дней", parts of day, clock times, "через N часов",
 * hourly ranges, rain/snow timing and warming/cooling outlooks.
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

    fun parse(raw: String, today: LocalDate): WeatherPeriod? =
        parse(raw, today.atTime(12, 0))

    fun parse(raw: String, now: LocalDateTime): WeatherPeriod? {
        val today = now.toLocalDate()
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

        parseRelativeHour(text, now)?.let { return WeatherPeriod.HourlyAt(it) }

        parseClockTarget(text, words, now, today, dateOffset, weekdayOffset, hasToday, hasTomorrow, hasAfterTomorrow)
            ?.let { return WeatherPeriod.HourlyAt(it) }

        parseRainOutlook(
            text, words, now, today, hasToday, hasTomorrow, hasAfterTomorrow, dateOffset,
        )?.let { return it }

        parseTrendOutlook(text, words, now, hasToday, hasTomorrow, hasAfterTomorrow, dateOffset)
            ?.let { return it }

        parseHourlyRange(
            text, words, now, hasToday, hasTomorrow, hasAfterTomorrow, dateOffset,
        )?.let { return it }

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

    private fun roundHour(target: LocalDateTime): LocalDateTime =
        if (target.minute >= 30) target.plusHours(1).withMinute(0).withSecond(0).withNano(0)
        else target.withMinute(0).withSecond(0).withNano(0)

    private fun hourFloor(at: LocalDateTime): LocalDateTime =
        at.withMinute(0).withSecond(0).withNano(0)

    private fun parseRelativeHour(text: String, now: LocalDateTime): LocalDateTime? {
        val pattern = Regex(
            "(?:через|in)\\s+(?:([a-zа-я0-9]+)\\s+)?(полчаса|час[а-я]*|ч\\.?|hours?|hour|минут[а-я]*|мин\\.?|minutes?|minute)",
        )
        val match = pattern.find(text) ?: return null
        val rawCount = match.groupValues[1]
        val unit = match.groupValues[2]
        if (unit == "полчаса") return roundHour(now.plusMinutes(30))
        val count = if (rawCount.isBlank()) 1 else parseCount(rawCount) ?: return null
        val minutes = when {
            unit.startsWith("час") || unit == "ч" || unit == "ч." || unit.startsWith("hour") -> count * 60L
            else -> count.toLong()
        }
        return roundHour(now.plusMinutes(minutes))
    }

    private fun parseClockTarget(
        text: String,
        words: List<String>,
        now: LocalDateTime,
        today: LocalDate,
        dateOffset: Int?,
        weekdayOffset: Int?,
        hasToday: Boolean,
        hasTomorrow: Boolean,
        hasAfterTomorrow: Boolean,
    ): LocalDateTime? {
        val clock = parseClockTime(text, words) ?: return null
        val (hour, minute) = clock
        val targetDate = when {
            dateOffset != null -> today.plusDays(dateOffset.toLong())
            weekdayOffset != null -> today.plusDays(weekdayOffset.toLong())
            hasAfterTomorrow -> today.plusDays(2)
            hasTomorrow -> today.plusDays(1)
            hasToday -> today
            else -> {
                val candidate = today.atTime(hour, minute)
                if (!candidate.isBefore(now) || candidate == now) today else today.plusDays(1)
            }
        }
        val target = targetDate.atTime(hour, minute)
        return roundHour(target)
    }

    private fun parseClockTime(text: String, words: List<String>): Pair<Int, Int>? {
        if (words.any { it == "полдень" || it == "noon" }) return 12 to 0
        if (words.any { it == "полночь" || it == "midnight" }) return 0 to 0
        Regex("(?<![\\d:])(\\d{1,2}):(\\d{2})(?![\\d:])").find(text)?.let { match ->
            var hour = match.groupValues[1].toIntOrNull() ?: return@let
            val minute = match.groupValues[2].toIntOrNull() ?: return@let
            if (hour !in 0..23 || minute !in 0..59) return@let
            hour = adjustHour(hour, text.substring(match.range.last + 1), words)
            return hour to minute
        }
        val pattern = Regex(
            "(?:^|\\s)(в|к|на|около)\\s+(\\d{1,2})(?!\\d)(?:\\s*(час[а-я]*|ч\\.?))?" +
                "(?:\\s+(утра|дня|вечера|ночи|утром|днем|вечером|ночью))?(?=\\s|$|[,.!?])",
        )
        for (match in pattern.findAll(text)) {
            val prep = match.groupValues[1]
            var hour = match.groupValues[2].toIntOrNull() ?: continue
            val hourWord = match.groupValues[3].takeIf { it.isNotEmpty() }
            val dayPart = match.groupValues[4].takeIf { it.isNotEmpty() }
            if (hour !in 0..23) continue
            if (prep == "на" && dayPart == null) continue
            if (prep == "на" && dayPart == "дня" && hourWord == null) continue
            val after = text.substring(match.range.last + 1).trimStart(' ', '.', ',', '!', '?', ';', ':')
            if (hourWord == null && dayPart == null) {
                // A bare hour is accepted only when nothing else follows ("в 18", "в пятницу в 18?").
                if (after.isNotEmpty()) continue
            }
            val tail = text.substring(match.range.last + 1)
            hour = adjustHour(hour, tail, words)
            if (hour !in 0..23) continue
            return hour to 0
        }
        return null
    }

    private fun adjustHour(hour: Int, tail: String, words: List<String>): Int {
        if (hour !in 1..11) return hour
        val tailWords = tail.split(Regex("[^a-zа-я0-9]+")).filter { it.isNotEmpty() }
        val dayWord = tailWords.firstOrNull { it in DAY_PART_WORDS } ?: words.firstOrNull { it in DAY_PART_WORDS }
        return when (dayWord) {
            "вечера", "вечером", "evening" -> if (hour in 1..11) hour + 12 else hour
            "дня", "днем", "afternoon" -> if (hour in 1..11) hour + 12 else hour
            "ночи", "ночью", "night" -> if (hour in 6..11) hour + 12 else hour
            else -> hour
        }
    }

    private fun parseHourlyRange(
        text: String,
        words: List<String>,
        now: LocalDateTime,
        hasToday: Boolean,
        hasTomorrow: Boolean,
        hasAfterTomorrow: Boolean,
        dateOffset: Int?,
    ): WeatherPeriod? {
        val hourlyWords = words.any { it.startsWith("почасов") } ||
            text.contains("по часам") || text.contains("по часу") ||
            text.contains("hourly")
        val countMatch = Regex(
            "(?:на|в)\\s+(?:ближайшие|ближайших|ближайший)?\\s*([a-zа-я0-9]+)\\s*час[а-я]*(?:\\s+вперед)?",
        ).let { pattern ->
            pattern.find(text)?.takeIf { !text.contains("через") }
        }
        val count = countMatch?.groupValues?.get(1)?.let { parseCount(it) }
        val daysMatch = Regex("(?:на|в)\\s+ближайшие\\s+сутки|(?:на|в)\\s+сутки").containsMatchIn(text)
        val hasHourCount = count != null && count in 1..24
        if (!hourlyWords && !hasHourCount && !daysMatch) return null

        val nowHour = hourFloor(now)
        val baseDayStart = when {
            dateOffset != null && dateOffset >= 0 -> now.toLocalDate().plusDays(dateOffset.toLong()).atStartOfDay()
            hasAfterTomorrow -> now.toLocalDate().plusDays(2).atStartOfDay()
            hasTomorrow -> now.toLocalDate().plusDays(1).atStartOfDay()
            else -> null
        }
        val requested = when {
            daysMatch -> 24
            hasHourCount -> count!!
            else -> 12
        }
        if (baseDayStart != null) {
            val hours = if (hasHourCount) requested else 24
            return WeatherPeriod.HourlyRange(baseDayStart, hours.coerceIn(1, 24), HourlyRangeKind.TOMORROW)
        }
        if (hourlyWords && hasToday) {
            val remaining = (24 - now.hour).coerceIn(1, 24)
            return WeatherPeriod.HourlyRange(nowHour, remaining, HourlyRangeKind.TODAY)
        }
        if (hasHourCount) {
            return WeatherPeriod.HourlyRange(nowHour, count!!.coerceIn(1, 24), HourlyRangeKind.HOURS)
        }
        if (daysMatch) {
            return WeatherPeriod.HourlyRange(nowHour, 24, HourlyRangeKind.HOURS)
        }
        return WeatherPeriod.HourlyRange(nowHour, 12, HourlyRangeKind.HOURLY)
    }

    private fun parseRainOutlook(
        text: String,
        words: List<String>,
        now: LocalDateTime,
        today: LocalDate,
        hasToday: Boolean,
        hasTomorrow: Boolean,
        hasAfterTomorrow: Boolean,
        dateOffset: Int?,
    ): WeatherPeriod? {
        val precipWords = words.filter {
            it.startsWith("дожд") || it.startsWith("снег") || it.startsWith("осадк") ||
                it.startsWith("ливн") || it.startsWith("морос")
        }
        if (precipWords.isEmpty()) return null
        val kind = when {
            precipWords.any { it.startsWith("снег") } -> PrecipKind.SNOW
            precipWords.any { it.startsWith("дожд") || it.startsWith("ливн") || it.startsWith("морос") } ->
                PrecipKind.RAIN
            else -> PrecipKind.ANY
        }
        val windowMatch = Regex(
            "(?:в|на)\\s+ближайш(?:ие|их|ий|ее)\\s+(?:(\\d{1,2}|[a-zа-я]+)\\s+)?час[а-я]*",
        ).find(text)
        val windowHours = when {
            windowMatch != null -> windowMatch.groupValues[1].takeIf { it.isNotEmpty() }
                ?.let { parseCount(it) } ?: if (text.contains("ближайший час")) 1 else 3
            text.contains("в ближайшее время") -> 3
            else -> null
        }
        val endWords = listOf("закончится", "кончится", "перестанет", "пройдет", "пройдут", "закончатся")
        val startWords = listOf("начнется", "начнутся", "пойдет", "пойдут", "начнет")
        val isEndQuestion = words.any { w -> endWords.any { w.startsWith(it) || it.startsWith(w) } }
        val isStartQuestion = words.any { w -> startWords.any { w.startsWith(it) || it.startsWith(w) } }
        val whenWord = words.any { it == "когда" || it == "скоро" } ||
            text.contains("во сколько") || text.contains("через сколько")
        val yesNo = text.contains("будет ли") || text.contains("будут ли") ||
            text.contains("ожидается ли") || text.contains("возможен ли") ||
            text.contains("возможны ли") || text.contains("пойдет ли") ||
            text.contains("есть ли") || text.contains("будет дождь") ||
            text.contains("будет снег") || text.contains("будут осадки")
        val timing = precipWords.isNotEmpty() && (whenWord || isEndQuestion || isStartQuestion)
        if (timing) {
            val question = if (isEndQuestion) RainQuestion.WHEN_END else RainQuestion.TIMING
            val start = when {
                dateOffset != null && dateOffset >= 0 ->
                    today.plusDays(dateOffset.toLong()).atStartOfDay()
                hasAfterTomorrow -> today.plusDays(2).atStartOfDay()
                hasTomorrow -> today.plusDays(1).atStartOfDay()
                else -> hourFloor(now)
            }
            val hours = when {
                windowHours != null -> windowHours
                start.toLocalDate() > today -> 24
                hasToday -> (24 - now.hour).coerceIn(1, 24)
                else -> 12
            }
            return WeatherPeriod.RainOutlook(start, hours.coerceIn(1, 24), kind, question)
        }
        if (windowHours != null && (yesNo || text.contains("ближайш"))) {
            return WeatherPeriod.RainOutlook(
                start = hourFloor(now),
                hours = windowHours.coerceIn(1, 24),
                precipKind = kind,
                question = RainQuestion.YES_NO,
            )
        }
        return null
    }

    private fun parseTrendOutlook(
        text: String,
        words: List<String>,
        now: LocalDateTime,
        hasToday: Boolean,
        hasTomorrow: Boolean,
        hasAfterTomorrow: Boolean,
        dateOffset: Int?,
    ): WeatherPeriod? {
        val warm = words.any {
            it.startsWith("потепле") || it == "теплее" || it == "потепление"
        }
        val cold = words.any {
            it.startsWith("похолод") || it == "холоднее" || it == "похолодание"
        }
        if (!warm && !cold) return null
        val asking = words.any { it == "когда" || it == "скоро" || it == "насколько" } ||
            text.contains("будет ли") || text.contains("станет ли")
        if (!asking) return null
        val start = when {
            dateOffset != null && dateOffset >= 0 ->
                now.toLocalDate().plusDays(dateOffset.toLong()).atStartOfDay()
            hasAfterTomorrow -> now.toLocalDate().plusDays(2).atStartOfDay()
            hasTomorrow -> now.toLocalDate().plusDays(1).atStartOfDay()
            else -> hourFloor(now)
        }
        val hours = when {
            start.toLocalDate() > now.toLocalDate() -> 24
            hasToday -> (24 - now.hour).coerceIn(1, 12)
            else -> 12
        }
        return WeatherPeriod.TrendOutlook(
            start = start,
            hours = hours,
            direction = if (warm && !cold) TrendDirection.WARM else TrendDirection.COLD,
        )
    }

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

    private val DAY_PART_WORDS = setOf(
        "утра", "утром", "morning", "дня", "днем", "afternoon",
        "вечера", "вечером", "evening", "ночи", "ночью", "night",
    )
}
