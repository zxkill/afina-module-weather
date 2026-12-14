package dev.afina.modules.weather

import dev.afina.core.integrations.WidgetAccent
import dev.afina.core.integrations.WidgetAction
import dev.afina.core.integrations.WidgetPayload
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal object WeatherReportBuilder {
    private val monthsGen = listOf(
        "января", "февраля", "марта", "апреля", "мая", "июня",
        "июля", "августа", "сентября", "октября", "ноября", "декабря",
    )

    private val cityIn = mapOf(
        "Магнитогорск" to "Магнитогорске",
        "Москва" to "Москве",
        "Санкт-Петербург" to "Санкт-Петербурге",
        "Казань" to "Казани",
        "Екатеринбург" to "Екатеринбурге",
        "Новосибирск" to "Новосибирске",
        "Владивосток" to "Владивостоке",
        "Краснодар" to "Краснодаре",
        "Самара" to "Самаре",
        "Уфа" to "Уфе",
        "Челябинск" to "Челябинске",
        "Омск" to "Омске",
        "Красноярск" to "Красноярске",
        "Иркутск" to "Иркутске",
        "Якутск" to "Якутске",
        "Сочи" to "Сочи",
        "Тюмень" to "Тюмени",
        "Саратов" to "Саратове",
        "Воронеж" to "Воронеже",
        "Ростов-на-Дону" to "Ростове-на-Дону",
        "Волгоград" to "Волгограде",
        "Пермь" to "Перми",
        "Тверь" to "Твери",
        "Нижний Новгород" to "Нижнем Новгороде",
        "Калининград" to "Калининграде",
        "Хабаровск" to "Хабаровске",
        "Томск" to "Томске",
        "Барнаул" to "Барнауле",
        "Ижевск" to "Ижевске",
        "Ульяновск" to "Ульяновске",
        "Рязань" to "Рязани",
        "Пенза" to "Пензе",
        "Липецк" to "Липецке",
        "Тула" to "Туле",
        "Киров" to "Кирове",
        "Астрахань" to "Астрахани",
        "Смоленск" to "Смоленске",
        "Курск" to "Курске",
        "Белгород" to "Белгороде",
        "Ставрополь" to "Ставрополе",
        "Архангельск" to "Архангельске",
        "Алматы" to "Алматы",
        "Минск" to "Минске",
        "Лондон" to "Лондоне",
        "Париж" to "Париже",
        "Берлин" to "Берлине",
        "Нью-Йорк" to "Нью-Йорке",
        "Дубай" to "Дубае",
        "Стамбул" to "Стамбуле",
        "Токио" to "Токио",
        "Пекин" to "Пекине",
        "Рим" to "Риме",
    )

    fun build(bundle: ForecastBundle, period: WeatherPeriod, today: LocalDate): WeatherReport {
        val place = bundle.place
        val where = cityWhere(place)
        val dailyByDate = bundle.daily.associateBy { it.date }

        fun dayAt(offset: Int): DailyWeather {
            if (offset < 0) {
                throw WeatherPeriodException(
                    "out_of_range",
                    "Эта дата уже прошла. Прогноз доступен начиная с сегодняшнего дня.",
                )
            }
            if (offset >= MAX_FORECAST_DAYS) {
                throw WeatherPeriodException(
                    "out_of_range",
                    "Прогноз Open-Meteo доступен максимум на $MAX_FORECAST_DAYS дней вперёд.",
                )
            }
            val target = today.plusDays(offset.toLong())
            dailyByDate[target]?.let { return it }
            return bundle.daily.getOrNull(offset) ?: throw WeatherPeriodException(
                "out_of_range",
                "На эту дату прогноза уже нет. Доступно дней: ${bundle.daily.size}.",
            )
        }

        var clamped = false
        val selected: List<Pair<Int, DailyWeather>> = when (period) {
            WeatherPeriod.Now -> {
                val todayDay = dailyByDate[today] ?: bundle.daily.firstOrNull()
                listOfNotNull(todayDay?.let { 0 to it })
            }
            is WeatherPeriod.Day -> listOf(period.offset to dayAt(period.offset))
            is WeatherPeriod.PartOfDay -> listOf(period.offset to dayAt(period.offset))
            is WeatherPeriod.Range -> {
                if (period.startOffset < 0) {
                    throw WeatherPeriodException(
                        "out_of_range",
                        "Эта дата уже прошла. Прогноз доступен начиная с сегодняшнего дня.",
                    )
                }
                if (period.startOffset >= MAX_FORECAST_DAYS) {
                    throw WeatherPeriodException(
                        "out_of_range",
                        "Прогноз Open-Meteo доступен максимум на $MAX_FORECAST_DAYS дней вперёд.",
                    )
                }
                val requested = period.days.coerceAtLeast(1)
                val limit = minOf(requested, MAX_FORECAST_DAYS - period.startOffset)
                val out = mutableListOf<Pair<Int, DailyWeather>>()
                for (i in 0 until limit) {
                    try {
                        out += (period.startOffset + i) to dayAt(period.startOffset + i)
                    } catch (e: WeatherPeriodException) {
                        if (out.isEmpty()) throw e
                        break
                    }
                }
                if (out.size < requested) clamped = true
                out
            }
            is WeatherPeriod.HourlyAt -> daysCovering(bundle, today, period.target, 1)
            is WeatherPeriod.HourlyRange -> daysCovering(bundle, today, period.start, period.hours)
            is WeatherPeriod.RainOutlook -> daysCovering(bundle, today, period.start, period.hours)
            is WeatherPeriod.TrendOutlook -> daysCovering(bundle, today, period.start, period.hours)
        }

        val todayDay = dailyByDate[today] ?: bundle.daily.firstOrNull()
        val periodLabel = periodLabel(period, selected, today)
        val rangeLabel = rangeLabel(period, selected.size)

        val text: String
        val displayText: String
        var hourlyPoint: HourlyPoint? = null
        var hourlyList: List<HourlyPoint> = emptyList()
        when {
            period is WeatherPeriod.Now -> {
                text = buildNowText(bundle, where, todayDay)
                displayText = buildNowDisplay(bundle, where, todayDay)
            }
            period is WeatherPeriod.PartOfDay -> {
                val day = selected.first().second
                hourlyPoint = findHourly(bundle, day.date, period.part.hour)
                val point = hourlyPoint
                if (point?.temperature != null) {
                    text = buildPartText(where, period, day.date, today, point)
                    displayText = buildPartDisplay(place, period, day.date, today, point)
                } else {
                    val prefix = spokenDayPrefix(day.date, today)
                    text = buildSingleDayText(bundle, where, prefix, day, includeCurrent = false)
                    displayText = buildSingleDayDisplay(bundle, place, day, today, includeCurrent = false)
                }
            }
            period is WeatherPeriod.HourlyAt -> {
                val point = resolveHourly(bundle, period.target)
                hourlyPoint = point
                hourlyList = listOf(point)
                text = buildHourlyAtText(where, today, point)
                displayText = buildHourlyAtDisplay(place, today, point)
            }
            period is WeatherPeriod.HourlyRange -> {
                val points = collectHourly(bundle, period.start, period.hours)
                hourlyList = points
                if (points.size == 1) {
                    val point = points.first()
                    hourlyPoint = point
                    text = buildHourlyAtText(where, today, point)
                    displayText = buildHourlyAtDisplay(place, today, point)
                } else {
                    val truncated = points.size < period.hours
                    text = buildHourlyRangeText(where, period, points, truncated)
                    displayText = buildHourlyRangeDisplay(where, period, points, truncated)
                }
            }
            period is WeatherPeriod.RainOutlook -> {
                val points = collectHourly(bundle, period.start, period.hours)
                hourlyList = points
                val summary = summarizeRain(where, period, points)
                text = summary
                displayText = summary + "\n" + hourlyLinesDisplay(where, points)
            }
            period is WeatherPeriod.TrendOutlook -> {
                val points = collectHourly(bundle, period.start, period.hours)
                hourlyList = points
                val summary = summarizeTrend(where, period, points, today)
                text = summary
                displayText = summary + "\n" + hourlyLinesDisplay(where, points)
            }
            period is WeatherPeriod.Range && selected.size >= 2 -> {
                text = buildRangeText(where, rangeLabel, selected, today, clamped)
                displayText = buildRangeDisplay(where, rangeLabel, selected, today, clamped)
            }
            else -> {
                val day = selected.first().second
                val offset = selected.first().first
                if (offset == 0) {
                    text = buildSingleDayText(bundle, where, "Сегодня", day, includeCurrent = true)
                    displayText = buildSingleDayDisplay(bundle, place, day, today, includeCurrent = true)
                } else {
                    text = buildSingleDayText(bundle, where, spokenDayPrefix(day.date, today), day, includeCurrent = false)
                    displayText = buildSingleDayDisplay(bundle, place, day, today, includeCurrent = false)
                }
            }
        }

        val modelText = when (period) {
            is WeatherPeriod.HourlyAt -> buildHourlyAtModelText(
                bundle, periodLabel, selected, today, hourlyPoint ?: resolveHourly(bundle, period.target),
            )
            is WeatherPeriod.HourlyRange, is WeatherPeriod.RainOutlook, is WeatherPeriod.TrendOutlook ->
                buildOutlookModelText(bundle, periodLabel, selected, today, text, hourlyList)
            else -> buildModelText(bundle, period, periodLabel, selected, today, hourlyPoint, clamped)
        }
        val data = buildData(
            bundle, period, periodLabel, selected, todayDay, today, clamped, hourlyPoint, hourlyList,
        )
        return WeatherReport(text, displayText, modelText, data)
    }

    private fun daysCovering(
        bundle: ForecastBundle,
        today: LocalDate,
        start: LocalDateTime,
        hours: Int,
    ): List<Pair<Int, DailyWeather>> {
        val byDate = bundle.daily.associateBy { it.date }
        val dates = (0 until hours.coerceAtLeast(1))
            .map { start.plusHours(it.toLong()).toLocalDate() }
            .distinct()
        return dates.mapNotNull { date ->
            val day = byDate[date] ?: return@mapNotNull null
            val offset = ChronoUnit.DAYS.between(today, date).toInt()
            if (offset < 0) null else offset to day
        }
    }

    // ------------------------------------------------------------------ speech

    private fun buildNowText(bundle: ForecastBundle, where: String, todayDay: DailyWeather?): String {
        val cur = bundle.current
        val sb = StringBuilder("Сейчас $where ${signed(cur.temperature)}°")
        cur.feelsLike?.let { sb.append(", ощущается как ${signed(it)}°") }
        sb.append(". ${cur.condition}")
        cur.windMs?.let { sb.append(", ветер $it м/с") }
        sb.append(".")
        if (todayDay != null) {
            val tail = mutableListOf<String>()
            tempRange(todayDay.minTemp, todayDay.maxTemp)?.let { tail += it }
            tail += lowerFirst(todayDay.condition)
            todayDay.precipitationChance?.let { tail += "вероятность осадков $it%" }
            sb.append(" Сегодня ").append(tail.joinToString(", ")).append(".")
        }
        return sb.toString()
    }

    private fun buildSingleDayText(
        bundle: ForecastBundle,
        where: String,
        prefix: String,
        day: DailyWeather,
        includeCurrent: Boolean,
    ): String {
        val parts = mutableListOf<String>()
        tempRange(day.minTemp, day.maxTemp)?.let { parts += it }
        parts += lowerFirst(day.condition)
        day.windMaxMs?.let { parts += "ветер до $it м/с" }
        day.precipitationChance?.let { parts += "вероятность осадков $it%" }
        val sb = StringBuilder(joinPrefixWhere(prefix, where))
        if (parts.isNotEmpty()) sb.append(": ").append(parts.joinToString(", ")).append(".")
        else sb.append(".")
        if (includeCurrent) {
            val cur = bundle.current
            sb.append(" Сейчас ${signed(cur.temperature)}°")
            cur.feelsLike?.let { sb.append(", ощущается как ${signed(it)}°") }
            cur.windMs?.let { sb.append(", ветер $it м/с") }
            sb.append(".")
        }
        return sb.toString()
    }

    private fun buildPartText(
        where: String,
        period: WeatherPeriod.PartOfDay,
        date: LocalDate,
        today: LocalDate,
        point: HourlyPoint,
    ): String {
        val prefix = partSpokenPrefix(date, today, period.part).replaceFirstChar { it.uppercaseChar() }
        val sb = StringBuilder("$prefix $where ${signed(point.temperature ?: 0)}°")
        point.feelsLike?.let { sb.append(", ощущается как ${signed(it)}°") }
        val condition = point.condition ?: weatherText(point.weatherCode)
        sb.append(". $condition")
        point.windMs?.let { sb.append(", ветер $it м/с") }
        point.precipitationChance?.let { sb.append(", вероятность осадков $it%") }
        sb.append(".")
        return sb.toString()
    }

    private fun buildRangeText(
        where: String,
        rangeLabel: String,
        selected: List<Pair<Int, DailyWeather>>,
        today: LocalDate,
        clamped: Boolean,
    ): String {
        val days = selected.map { it.second }
        val sb = StringBuilder()
        if (days.size <= 2) {
            val title = when {
                rangeLabel.startsWith("на ") -> "На " + rangeLabel.removePrefix("на ")
                else -> "Прогноз $rangeLabel"
            }
            val items = days.joinToString("; ") { day ->
                val dayWord = when (day.date) {
                    today -> "сегодня"
                    today.plusDays(1) -> "завтра"
                    today.plusDays(2) -> "послезавтра"
                    else -> weekdayInRu(day.date.dayOfWeek)
                }
                val pieces = mutableListOf<String>()
                tempRange(day.minTemp, day.maxTemp)?.let { pieces += it }
                pieces += lowerFirst(day.condition)
                day.precipitationChance?.let { pieces += "осадки $it%" }
                "$dayWord ${pieces.joinToString(", ")}"
            }
            sb.append("$title $where: $items.")
        } else {
            val dates = rangeDatesLabel(days)
            val minAll = days.mapNotNull { it.minTemp }.minOrNull()
            val maxAll = days.mapNotNull { it.maxTemp }.maxOrNull()
            val temperature = when {
                minAll != null && maxAll != null -> "от ${signed(minAll)}° до ${signed(maxAll)}°"
                maxAll != null -> "до ${signed(maxAll)}°"
                minAll != null -> "от ${signed(minAll)}°"
                else -> null
            }
            sb.append("Прогноз $where $rangeLabel ($dates)")
            if (temperature != null) sb.append(": $temperature") else sb.append(": подробности на экране")
            sb.append(".")
            val precipDays = days.filter { (it.precipitationChance ?: 0) >= 50 }
            val maxChance = days.mapNotNull { it.precipitationChance }.maxOrNull()
            if (precipDays.isNotEmpty()) {
                sb.append(" Осадки вероятны ").append(joinWithAnd(precipDays.map { weekdayInRu(it.date.dayOfWeek) })).append(".")
            } else if (maxChance != null) {
                if (maxChance >= 30) sb.append(" Небольшая вероятность осадков в отдельные дни.")
                else sb.append(" Осадки маловероятны.")
            }
            sb.append(" Подробный прогноз на экране.")
        }
        if (clamped) {
            sb.append(" Open-Meteo даёт прогноз максимум на $MAX_FORECAST_DAYS дней — показаны доступные ${days.size} ${pluralDays(days.size)}.")
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ hourly

    private fun hourFloor(at: LocalDateTime): LocalDateTime =
        at.withMinute(0).withSecond(0).withNano(0)

    private fun resolveHourly(bundle: ForecastBundle, target: LocalDateTime): HourlyPoint {
        val targetDate = target.toLocalDate()
        val dayPoints = bundle.hourly.filter {
            it.time.toLocalDate() == targetDate && (it.temperature != null || it.weatherCode != null)
        }
        if (dayPoints.isNotEmpty()) {
            val rounded = hourFloor(target)
            return dayPoints.firstOrNull { it.time == rounded }
                ?: dayPoints.firstOrNull { it.time == target }
                ?: dayPoints.minByOrNull { abs(ChronoUnit.MINUTES.between(it.time, target)) }!!
        }
        val firstDate = bundle.hourly.firstOrNull()?.time?.toLocalDate()
        val lastDate = bundle.hourly.lastOrNull()?.time?.toLocalDate()
        val message = when {
            firstDate != null && targetDate < firstDate ->
                "Это время уже прошло. Прогноз по часам доступен начиная с текущего часа."
            lastDate != null && targetDate > lastDate ->
                "Прогноз по часам доступен максимум на $MAX_FORECAST_DAYS дней вперёд."
            else -> "Нет почасового прогноза на это время."
        }
        throw WeatherPeriodException("out_of_range", message)
    }

    private fun collectHourly(bundle: ForecastBundle, start: LocalDateTime, hours: Int): List<HourlyPoint> {
        val startHour = hourFloor(start)
        val requested = hours.coerceIn(1, 24)
        val points = mutableListOf<HourlyPoint>()
        var firstError: WeatherPeriodException? = null
        for (i in 0 until requested) {
            try {
                points += resolveHourly(bundle, startHour.plusHours(i.toLong()))
            } catch (e: WeatherPeriodException) {
                if (points.isEmpty()) firstError = e
                break
            }
        }
        if (points.isEmpty()) {
            throw firstError ?: WeatherPeriodException("out_of_range", "Нет почасового прогноза на этот срок.")
        }
        return points
    }

    private fun hourText(time: LocalDateTime): String = time.format(DateTimeFormatter.ofPattern("HH:mm"))

    private fun hourlySpokenPrefix(time: LocalDateTime, today: LocalDate): String {
        val clock = hourText(time)
        return when (time.toLocalDate()) {
            today -> "Сегодня в $clock"
            today.plusDays(1) -> "Завтра в $clock"
            today.plusDays(2) -> "Послезавтра в $clock"
            else -> weekdayInRu(time.dayOfWeek).replaceFirstChar { it.uppercaseChar() } + " в $clock"
        }
    }

    private fun hourDisplayLabel(time: LocalDateTime, firstTime: LocalDateTime): String =
        if (time.toLocalDate() == firstTime.toLocalDate()) hourText(time)
        else "${time.dayOfMonth}.${time.monthValue.toString().padStart(2, '0')} ${hourText(time)}"

    private fun formatHourPoint(point: HourlyPoint): String {
        val parts = mutableListOf<String>()
        point.temperature?.let { parts += "${signed(it)}°" }
        parts += lowerFirst(point.condition ?: weatherText(point.weatherCode))
        point.windMs?.let { parts += "ветер $it м/с" }
        val precip = buildString {
            point.precipitationChance?.let { append("$it%") }
            point.precipitationMm?.takeIf { it >= 0.05 }?.let { mm ->
                if (isNotEmpty()) append(", ")
                append("${number(mm)} мм")
            }
        }
        if (precip.isNotEmpty()) parts += "осадки $precip"
        return parts.joinToString(", ")
    }

    private fun buildHourlyAtText(
        where: String,
        today: LocalDate,
        point: HourlyPoint,
    ): String {
        val prefix = hourlySpokenPrefix(point.time, today)
        val sb = StringBuilder("$prefix $where ${signed(point.temperature ?: 0)}°")
        point.feelsLike?.let { sb.append(", ощущается как ${signed(it)}°") }
        sb.append(". ").append(point.condition ?: weatherText(point.weatherCode))
        point.windMs?.let { sb.append(", ветер $it м/с") }
        point.precipitationChance?.let { sb.append(", вероятность осадков $it%") }
        point.precipitationMm?.takeIf { it >= 0.05 }?.let { sb.append(", осадки ${number(it)} мм") }
        sb.append(".")
        return sb.toString()
    }

    private fun buildHourlyAtDisplay(
        place: Place,
        today: LocalDate,
        point: HourlyPoint,
    ): String {
        val date = point.time.toLocalDate()
        val dayWord = when (date) {
            today -> "Сегодня"
            today.plusDays(1) -> "Завтра"
            today.plusDays(2) -> "Послезавтра"
            else -> weekdayName(date.dayOfWeek).replaceFirstChar { it.uppercaseChar() }
        }
        val sb = StringBuilder()
        sb.append("$dayWord, ${date.dayOfMonth} ${monthGen(date.monthValue - 1)}, ${hourText(point.time)}, ${place.name}:")
        sb.append("\n${signed(point.temperature ?: 0)}°")
        point.feelsLike?.let { sb.append(", ощущается как ${signed(it)}°") }
        sb.append("\n").append(point.condition ?: weatherText(point.weatherCode))
        point.windMs?.let { sb.append(", ветер $it м/с") }
        val precip = buildString {
            point.precipitationChance?.let { append("вероятность $it%") }
            point.precipitationMm?.takeIf { it >= 0.05 }?.let { mm ->
                if (isNotEmpty()) append(", ")
                append("${number(mm)} мм")
            }
        }
        if (precip.isNotEmpty()) sb.append("\nОсадки: $precip.")
        return sb.toString()
    }

    private fun hourlyRangePhrase(period: WeatherPeriod.HourlyRange, count: Int): String =
        when (period.kind) {
            HourlyRangeKind.TODAY -> "на сегодня"
            HourlyRangeKind.TOMORROW -> "на завтра"
            HourlyRangeKind.HOURS, HourlyRangeKind.HOURLY ->
                "на ближайшие $count ${pluralHours(count)}"
        }

    private fun hoursDateRangeLabel(points: List<HourlyPoint>): String {
        val first = points.first().time.toLocalDate()
        val last = points.last().time.toLocalDate()
        return if (first == last) dateLabel(first) else "${dateLabel(first)} – ${dateLabel(last)}"
    }

    private fun buildHourlyRangeText(
        where: String,
        period: WeatherPeriod.HourlyRange,
        points: List<HourlyPoint>,
        truncated: Boolean,
    ): String {
        val temps = points.mapNotNull { it.temperature }
        val range = when {
            temps.isNotEmpty() -> {
                val minT = temps.min()
                val maxT = temps.max()
                if (minT == maxT) "около ${signed(minT)}°"
                else "от ${signed(minT)}° до ${signed(maxT)}°"
            }
            else -> null
        }
        val sb = StringBuilder("Почасовой прогноз $where ${hourlyRangePhrase(period, points.size)}")
        if (range != null) sb.append(": $range.") else sb.append(".")
        val intervals = intervalsOf(points.indices.filter { hourIsWet(points[it], PrecipKind.ANY) })
        val hasPrecipData = points.any { it.precipitationChance != null || it.precipitationMm != null }
        if (intervals.isNotEmpty()) {
            sb.append(" Осадки ожидаются ")
                .append(intervals.take(3).joinToString(", ") { intervalText(points, it) })
                .append(".")
        } else if (hasPrecipData) {
            sb.append(" Осадков не ожидается.")
        }
        if (truncated) {
            sb.append(" Показаны первые ${points.size} ${pluralHours(points.size)}.")
        }
        if (points.size > 2) sb.append(" Подробности на экране.")
        return sb.toString()
    }

    private fun buildHourlyRangeDisplay(
        where: String,
        period: WeatherPeriod.HourlyRange,
        points: List<HourlyPoint>,
        truncated: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.append("Почасовой прогноз $where ${hourlyRangePhrase(period, points.size)} (${hoursDateRangeLabel(points)}):")
        val firstTime = points.first().time
        for (point in points) {
            sb.append("\n• ${hourDisplayLabel(point.time, firstTime)} — ${formatHourPoint(point)}")
        }
        if (truncated) {
            sb.append("\nПоказаны первые ${points.size} ${pluralHours(points.size)}.")
        }
        return sb.toString()
    }

    private fun hourlyLinesDisplay(where: String, points: List<HourlyPoint>): String {
        val sb = StringBuilder("По часам $where (${hoursDateRangeLabel(points)}):")
        val firstTime = points.first().time
        for (point in points) {
            sb.append("\n• ${hourDisplayLabel(point.time, firstTime)} — ${formatHourPoint(point)}")
        }
        return sb.toString()
    }

    private fun hourIsWet(point: HourlyPoint, kind: PrecipKind): Boolean {
        val codeKind = precipitationKindOf(point.weatherCode)
        val precip = point.precipitationMm ?: 0.0
        val chance = point.precipitationChance ?: 0
        val signal = codeKind != null || precip >= 0.1 || chance >= 55
        if (!signal) return false
        return when (kind) {
            PrecipKind.ANY -> true
            PrecipKind.RAIN -> when (codeKind) {
                PrecipKind.SNOW -> false
                PrecipKind.RAIN, PrecipKind.ANY -> true
                null -> (precip >= 0.1 || chance >= 55) && (point.temperature ?: 1) > 0
            }
            PrecipKind.SNOW -> when (codeKind) {
                PrecipKind.RAIN, PrecipKind.ANY -> false
                PrecipKind.SNOW -> true
                null -> (precip >= 0.1 || chance >= 55) && (point.temperature ?: 1) <= 0
            }
        }
    }

    private fun intervalsOf(indices: List<Int>): List<IntRange> {
        if (indices.isEmpty()) return emptyList()
        val out = mutableListOf<IntRange>()
        var start = indices.first()
        var prev = start
        for (i in indices.drop(1)) {
            if (i == prev + 1) {
                prev = i
            } else {
                out += start..prev
                start = i
                prev = i
            }
        }
        out += start..prev
        return out
    }

    private fun intervalText(points: List<HourlyPoint>, range: IntRange): String {
        val start = points[range.first].time
        val end = if (range.last + 1 < points.size) {
            points[range.last + 1].time
        } else {
            points[range.last].time.plusHours(1)
        }
        val firstTime = points.first().time
        return "с ${hourDisplayLabel(start, firstTime)} до ${hourDisplayLabel(end, firstTime)}"
    }

    private fun summarizeRain(
        where: String,
        period: WeatherPeriod.RainOutlook,
        points: List<HourlyPoint>,
    ): String {
        val kind = period.precipKind
        val noun = when (kind) {
            PrecipKind.RAIN -> "дождь"
            PrecipKind.SNOW -> "снег"
            PrecipKind.ANY -> "осадки"
        }
        val nounGen = when (kind) {
            PrecipKind.RAIN -> "дождя"
            PrecipKind.SNOW -> "снега"
            PrecipKind.ANY -> "осадков"
        }
        val expected = if (kind == PrecipKind.ANY) "ожидаются" else "ожидается"
        val going = if (kind == PrecipKind.ANY) "идут" else "идёт"
        val ends = if (kind == PrecipKind.ANY) "закончатся" else "закончится"
        val pronoun = if (kind == PrecipKind.ANY) "они" else "он"
        val count = points.size
        val plural = pluralHours(count)
        val wet = points.indices.filter { hourIsWet(points[it], kind) }
        val maxChance = points.mapNotNull { it.precipitationChance }.maxOrNull()

        if (period.question == RainQuestion.YES_NO) {
            if (wet.isEmpty()) {
                return "Нет, в ближайшие $count $plural $where $nounGen не ожидается."
            }
            val first = wet.first()
            val chance = points[first].precipitationChance ?: maxChance
            val chancePart = chance?.let { ", вероятность до $it%" } ?: ""
            return if (first == 0) {
                "Да, в ближайший час $expected $noun$chancePart."
            } else {
                "Да, $noun $expected около ${hourText(points[first].time)}$chancePart."
            }
        }

        if (wet.isEmpty()) {
            return if (period.question == RainQuestion.WHEN_END) {
                "Сейчас $nounGen нет, и в ближайшие $count $plural $pronoun не ожидается."
            } else {
                "В ближайшие $count $plural $where $nounGen не ожидается."
            }
        }
        val intervals = intervalsOf(wet)
        val first = intervals.first()
        if (first.first == 0) {
            if (first.last == points.lastIndex) {
                return "Сейчас $going $noun, и в ближайшие $count $plural $pronoun не $ends."
            }
            val endTime = hourText(points[first.last + 1].time)
            return "Сейчас $going $noun, $pronoun $ends около $endTime."
        }
        val startTime = hourText(points[first.first].time)
        val endPart = if (first.last < points.lastIndex) {
            val endTime = hourText(points[first.last + 1].time)
            " и $ends около $endTime"
        } else ""
        val nounCap = noun.replaceFirstChar { it.uppercaseChar() }
        return if (period.question == RainQuestion.WHEN_END) {
            "Сейчас $nounGen нет. Ближайший $noun $expected около $startTime$endPart."
        } else {
            "$nounCap $expected около $startTime$endPart."
        }
    }

    private fun summarizeTrend(
        where: String,
        period: WeatherPeriod.TrendOutlook,
        points: List<HourlyPoint>,
        today: LocalDate,
    ): String {
        val temps = points.mapIndexedNotNull { index, point -> point.temperature?.let { index to it } }
        if (temps.isEmpty()) return "Нет данных о температуре на этот срок."
        val firstTemp = points.first().temperature ?: temps.first().second
        val startDate = points.first().time.toLocalDate()
        val count = points.size
        val whereCap = where.replaceFirstChar { it.uppercaseChar() }
        val heading = when {
            startDate == today -> "$whereCap в ближайшие $count ${pluralHours(count)}"
            startDate == today.plusDays(1) -> "Завтра $where"
            startDate == today.plusDays(2) -> "Послезавтра $where"
            else -> "${weekdayInRu(startDate.dayOfWeek).replaceFirstChar { it.uppercaseChar() }} $where"
        }
        return if (period.direction == TrendDirection.WARM) {
            val maxTemp = temps.maxOf { it.second }
            val maxIndex = temps.first { it.second == maxTemp }.first
            if (maxTemp <= firstTemp) {
                "$heading заметного потепления не ожидается: около ${signed(firstTemp)}°."
            } else {
                "$heading: к ${hourText(points[maxIndex].time)} потеплеет до ${signed(maxTemp)}° (сейчас ${signed(firstTemp)}°)."
            }
        } else {
            val minTemp = temps.minOf { it.second }
            val minIndex = temps.first { it.second == minTemp }.first
            if (minTemp >= firstTemp) {
                "$heading заметного похолодания не ожидается: около ${signed(firstTemp)}°."
            } else {
                "$heading: к ${hourText(points[minIndex].time)} похолодает до ${signed(minTemp)}° (сейчас ${signed(firstTemp)}°)."
            }
        }
    }

    private fun hourlyModelLine(point: HourlyPoint, today: LocalDate): String {
        val date = point.time.toLocalDate()
        val dayWord = when (date) {
            today -> "сегодня"
            today.plusDays(1) -> "завтра"
            today.plusDays(2) -> "послезавтра"
            else -> weekdayInRu(date.dayOfWeek)
        }
        val sb = StringBuilder("${hourText(point.time)} ($dayWord, $date): ")
        sb.append(point.temperature?.let { "${signed(it)}°" } ?: "температура неизвестна")
        point.feelsLike?.let { sb.append(" (ощущается как ${signed(it)}°)") }
        sb.append(", ").append(lowerFirst(point.condition ?: weatherText(point.weatherCode)))
        point.windMs?.let { sb.append(", ветер $it м/с") }
        point.precipitationChance?.let { sb.append(", вероятность осадков $it%") }
        point.precipitationMm?.takeIf { it >= 0.05 }?.let { sb.append(", осадки ${number(it)} мм") }
        sb.append(".")
        return sb.toString()
    }

    // ----------------------------------------------------------------- display

    private fun buildNowDisplay(
        bundle: ForecastBundle,
        where: String,
        todayDay: DailyWeather?,
    ): String {
        val cur = bundle.current
        val sb = StringBuilder()
        sb.append("Сейчас $where ${signed(cur.temperature)}°")
        cur.feelsLike?.let { sb.append(", ощущается как ${signed(it)}°") }
        sb.append(".\n${cur.condition}")
        cur.windMs?.let { sb.append(", ветер $it м/с") }
        compass(cur.windDirectionDeg)?.let { sb.append(" ($it)") }
        sb.append(".")
        val details = mutableListOf<String>()
        cur.humidity?.let { details += "влажность $it%" }
        cur.pressureHpa?.let { details += "давление ${(it * 0.750062).roundToInt()} мм рт. ст." }
        cur.cloudCover?.let { details += "облачность $it%" }
        cur.precipitationMm?.takeIf { it >= 0.05 }?.let { details += "осадки сейчас ${number(it)} мм" }
        if (details.isNotEmpty()) sb.append("\n").append(details.joinToString(", ").replaceFirstChar { it.uppercaseChar() }).append(".")
        if (todayDay != null) {
            sb.append("\n\n").append(dayHeading("Сегодня", todayDay.date, bundle.place)).append(":")
            sb.append("\n").append(dayDetailLines(todayDay).joinToString("\n"))
        }
        return sb.toString()
    }

    private fun buildSingleDayDisplay(
        bundle: ForecastBundle,
        place: Place,
        day: DailyWeather,
        today: LocalDate,
        includeCurrent: Boolean,
    ): String {
        val headingWord = when (day.date) {
            today -> "Сегодня"
            today.plusDays(1) -> "Завтра"
            today.plusDays(2) -> "Послезавтра"
            else -> weekdayName(day.date.dayOfWeek).replaceFirstChar { it.uppercaseChar() }
        }
        val sb = StringBuilder()
        sb.append(dayHeading(headingWord, day.date, place)).append(":")
        sb.append("\n").append(dayDetailLines(day).joinToString("\n"))
        if (includeCurrent) {
            val cur = bundle.current
            sb.append("\nСейчас: ${signed(cur.temperature)}°")
            cur.feelsLike?.let { sb.append(", ощущается как ${signed(it)}°") }
            cur.windMs?.let { sb.append(", ветер $it м/с") }
            sb.append(".")
        }
        return sb.toString()
    }

    private fun buildPartDisplay(
        place: Place,
        period: WeatherPeriod.PartOfDay,
        date: LocalDate,
        today: LocalDate,
        point: HourlyPoint,
    ): String {
        val prefix = partSpokenPrefix(date, today, period.part)
        val sb = StringBuilder()
        sb.append(prefix.replaceFirstChar { it.uppercaseChar() })
        sb.append(", ").append(date.dayOfMonth).append(" ").append(monthGen(date.monthValue - 1))
        sb.append(", ").append(place.name).append(":")
        sb.append("\n").append(signed(point.temperature ?: 0)).append("°")
        point.feelsLike?.let { sb.append(", ощущается как ${signed(it)}°") }
        sb.append("\n").append(point.condition ?: weatherText(point.weatherCode))
        point.windMs?.let { sb.append(", ветер $it м/с") }
        point.precipitationChance?.let { sb.append("\nВероятность осадков: $it%.") }
        return sb.toString()
    }

    private fun buildRangeDisplay(
        where: String,
        rangeLabel: String,
        selected: List<Pair<Int, DailyWeather>>,
        today: LocalDate,
        clamped: Boolean,
    ): String {
        val days = selected.map { it.second }
        val sb = StringBuilder()
        sb.append("Прогноз $where $rangeLabel (${rangeDatesLabel(days)}):")
        for (day in days) {
            val name = when (day.date) {
                today -> "Сегодня"
                today.plusDays(1) -> "Завтра"
                today.plusDays(2) -> "Послезавтра"
                else -> weekdayName(day.date.dayOfWeek).replaceFirstChar { it.uppercaseChar() }
            }
            val pieces = mutableListOf<String>()
            tempRange(day.minTemp, day.maxTemp)?.let { pieces += it }
            pieces += lowerFirst(day.condition)
            day.windMaxMs?.let { pieces += "ветер до $it м/с" }
            val precip = buildString {
                day.precipitationChance?.let { append("$it%") }
                day.precipitationSumMm?.takeIf { it >= 0.05 }?.let { sum ->
                    if (isNotEmpty()) append(", ")
                    append("${number(sum)} мм")
                }
            }
            if (precip.isNotEmpty()) pieces += "осадки $precip"
            sb.append("\n• $name, ${day.date.dayOfMonth} ${monthGen(day.date.monthValue - 1)}: ${pieces.joinToString(", ")}")
        }
        if (clamped) {
            sb.append("\nOpen-Meteo даёт прогноз максимум на $MAX_FORECAST_DAYS дней — показаны доступные ${days.size} ${pluralDays(days.size)}.")
        }
        return sb.toString()
    }

    private fun dayHeading(word: String, date: LocalDate, place: Place): String =
        "$word, ${date.dayOfMonth} ${monthGen(date.monthValue - 1)}, ${place.name}"

    private fun dayDetailLines(day: DailyWeather): List<String> {
        val lines = mutableListOf<String>()
        val temp = buildString {
            append(tempRange(day.minTemp, day.maxTemp) ?: "—")
            feelsRange(day.feelsMin, day.feelsMax)?.let { append(", ощущается как $it") }
        }
        lines += temp
        lines += day.condition
        val wind = buildString {
            append("Ветер")
            day.windMaxMs?.let { append(" до $it м/с") }
            compass(day.windDirectionDeg)?.let { append(" ($it)") }
            day.windGustMaxMs?.let { append(", порывы до $it м/с") }
            append(".")
        }
        if (day.windMaxMs != null || day.windGustMaxMs != null || day.windDirectionDeg != null) lines += wind
        val precip = buildString {
            append("Осадки: ")
            val chance = day.precipitationChance
            val sum = day.precipitationSumMm?.takeIf { it >= 0.05 }
            when {
                chance != null && sum != null -> append("$chance%, ${number(sum)} мм.")
                chance != null -> append("$chance%.")
                sum != null -> append("${number(sum)} мм.")
                else -> return@buildString
            }
        }
        if (precip != "Осадки: ") lines += precip
        day.uvIndexMax?.let { lines += "УФ-индекс: ${number(it)}." }
        val sun = buildString {
            day.sunrise?.let { append("восход ${timePart(it)}") }
            day.sunset?.let {
                if (isNotEmpty()) append(", ")
                append("закат ${timePart(it)}")
            }
        }
        if (sun.isNotEmpty()) lines += sun.replaceFirstChar { it.uppercaseChar() } + "."
        return lines
    }

    // ------------------------------------------------------------------- model

    private fun modelIntro(bundle: ForecastBundle, periodLabel: String, today: LocalDate): String {
        val place = bundle.place
        val sb = StringBuilder()
        sb.append("Погода Open-Meteo, город: ${place.name}")
        place.admin1?.takeIf { it.isNotBlank() && it != place.name }?.let { sb.append(", регион: $it") }
        place.country?.takeIf { it.isNotBlank() }?.let { sb.append(", страна: $it") }
        val updated = bundle.current.time?.let { formatIsoTime(it) } ?: "только что"
        sb.append("; часовой пояс: ${bundle.timezone}; запрос: $periodLabel; дата: $today (${weekdayName(today.dayOfWeek)}); обновлено: $updated.")
        return sb.toString()
    }

    private fun currentModelLine(cur: CurrentWeather): String {
        val sb = StringBuilder("Сейчас: ${signed(cur.temperature)}°")
        cur.feelsLike?.let { sb.append(" (ощущается как ${signed(it)}°)") }
        sb.append(", ${lowerFirst(cur.condition)}")
        cur.windMs?.let { sb.append(", ветер $it м/с") }
        compass(cur.windDirectionDeg)?.let { sb.append(" ($it)") }
        cur.humidity?.let { sb.append(", влажность $it%") }
        cur.pressureHpa?.let { sb.append(", давление ${(it * 0.750062).roundToInt()} мм рт. ст.") }
        cur.cloudCover?.let { sb.append(", облачность $it%") }
        cur.precipitationMm?.let { sb.append(", осадки ${number(it)} мм") }
        sb.append(".")
        return sb.toString()
    }

    private fun buildModelText(
        bundle: ForecastBundle,
        period: WeatherPeriod,
        periodLabel: String,
        selected: List<Pair<Int, DailyWeather>>,
        today: LocalDate,
        hourlyPoint: HourlyPoint?,
        clamped: Boolean,
    ): String {
        val sb = StringBuilder(modelIntro(bundle, periodLabel, today))
        if (clamped) sb.append(" Запрошенный срок больше 16 дней, показаны доступные дни.")
        sb.append("\n").append(currentModelLine(bundle.current))
        if (period is WeatherPeriod.PartOfDay && hourlyPoint != null) {
            sb.append("\n").append(partSpokenPrefix(selected.first().second.date, today, period.part))
                .append(": ${hourlyPoint.time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))}")
            hourlyPoint.temperature?.let { sb.append(", ${signed(it)}°") }
            hourlyPoint.feelsLike?.let { sb.append(" (ощущается как ${signed(it)}°)") }
            hourlyPoint.condition?.let { sb.append(", ${lowerFirst(it)}") }
            hourlyPoint.windMs?.let { sb.append(", ветер $it м/с") }
            hourlyPoint.precipitationChance?.let { sb.append(", вероятность осадков $it%") }
            hourlyPoint.precipitationMm?.takeIf { it >= 0.05 }?.let { sb.append(", осадки ${number(it)} мм") }
            sb.append(".")
        }
        for ((_, day) in selected) sb.append("\n").append(dayModelLine(day, today))
        return sb.toString()
    }

    private fun buildHourlyAtModelText(
        bundle: ForecastBundle,
        periodLabel: String,
        selected: List<Pair<Int, DailyWeather>>,
        today: LocalDate,
        point: HourlyPoint,
    ): String {
        val sb = StringBuilder(modelIntro(bundle, periodLabel, today))
        sb.append("\n").append(currentModelLine(bundle.current))
        sb.append("\nПочасовой прогноз: ").append(hourlyModelLine(point, today))
        for ((_, day) in selected) sb.append("\n").append(dayModelLine(day, today))
        return sb.toString()
    }

    private fun buildOutlookModelText(
        bundle: ForecastBundle,
        periodLabel: String,
        selected: List<Pair<Int, DailyWeather>>,
        today: LocalDate,
        summary: String,
        points: List<HourlyPoint>,
    ): String {
        val sb = StringBuilder(modelIntro(bundle, periodLabel, today))
        sb.append("\n").append(currentModelLine(bundle.current))
        sb.append("\nИтог: ").append(summary)
        sb.append("\nПо часам:")
        for (point in points) sb.append("\n").append(hourlyModelLine(point, today))
        for ((_, day) in selected) sb.append("\n").append(dayModelLine(day, today))
        return sb.toString()
    }

    private fun dayModelLine(day: DailyWeather, today: LocalDate): String {
        val name = when (day.date) {
            today -> "Сегодня"
            today.plusDays(1) -> "Завтра"
            today.plusDays(2) -> "Послезавтра"
            else -> weekdayName(day.date.dayOfWeek).replaceFirstChar { it.uppercaseChar() }
        }
        val sb = StringBuilder()
        sb.append("$name, ${day.date} (${weekdayName(day.date.dayOfWeek)}): ")
        val temp = tempRange(day.minTemp, day.maxTemp)
        feelsRange(day.feelsMin, day.feelsMax)?.let {
            if (temp != null) sb.append(temp) else sb.append("температура неизвестна")
            sb.append(", ощущается как $it")
        } ?: run {
            if (temp != null) sb.append(temp) else sb.append("температура неизвестна")
        }
        sb.append("; ${lowerFirst(day.condition)}")
        day.windMaxMs?.let { sb.append("; ветер до $it м/с") }
        compass(day.windDirectionDeg)?.let { sb.append(" ($it)") }
        day.windGustMaxMs?.let { sb.append(", порывы до $it м/с") }
        day.precipitationChance?.let { sb.append("; вероятность осадков $it%") }
        day.precipitationSumMm?.let { sb.append(", ${number(it)} мм") }
        day.uvIndexMax?.let { sb.append("; УФ-индекс ${number(it)}") }
        day.sunrise?.let { sb.append("; восход ${timePart(it)}") }
        day.sunset?.let { sb.append(", закат ${timePart(it)}") }
        sb.append(".")
        return sb.toString()
    }

    // -------------------------------------------------------------------- data

    private fun buildData(
        bundle: ForecastBundle,
        period: WeatherPeriod,
        periodLabel: String,
        selected: List<Pair<Int, DailyWeather>>,
        todayDay: DailyWeather?,
        today: LocalDate,
        clamped: Boolean,
        hourlyPoint: HourlyPoint?,
        hourlyList: List<HourlyPoint>,
    ): JsonObject {
        val place = bundle.place
        val cur = bundle.current
        return buildJsonObject {
            put("city", place.name)
            put("source", "open-meteo")
            put("updatedAt", bundle.fetchedAt)
            put("latitude", place.latitude)
            put("longitude", place.longitude)
            place.country?.let { put("country", it) }
            place.admin1?.let { put("region", it) }
            put("timezone", bundle.timezone)
            put("today", today.toString())
            put("when", periodCode(period))
            put("period", periodLabel)
            put("clamped", clamped)
            put("current", currentJson(cur))
            put("days", buildJsonArray { selected.forEach { (_, day) -> add(dayJson(day, today)) } })
            hourlyPoint?.let { point -> put("hourly", hourlyJson(point)) }
            if (hourlyList.isNotEmpty()) {
                put("hours", buildJsonArray { hourlyList.forEach { add(hourlyJson(it)) } })
            }

            // Backward-compatible top-level fields from the first module version.
            put("temperature", cur.temperature)
            cur.feelsLike?.let { put("feelsLike", it) }
            put("condition", cur.condition)
            cur.windMs?.let { put("windMs", it) }
            todayDay?.let { day ->
                day.minTemp?.let { put("minToday", it) }
                day.maxTemp?.let { put("maxToday", it) }
                day.precipitationChance?.let { put("precipitationChance", it) }
            }
            when (val p = period) {
                is WeatherPeriod.Day -> put("dayOffset", p.offset)
                is WeatherPeriod.PartOfDay -> {
                    put("dayOffset", p.offset)
                    put("partOfDay", p.part.name.lowercase(Locale.ROOT))
                }
                is WeatherPeriod.Range -> {
                    put("startOffset", p.startOffset)
                    put("requestedDays", p.days)
                    put("daysCount", selected.size)
                }
                is WeatherPeriod.HourlyAt -> {
                    put("target", p.target.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                    put("dayOffset", ChronoUnit.DAYS.between(today, p.target.toLocalDate()).toInt())
                }
                is WeatherPeriod.HourlyRange -> {
                    put("start", p.start.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                    put("requestedHours", p.hours)
                    put("hoursCount", hourlyList.size)
                    put("rangeKind", p.kind.name.lowercase(Locale.ROOT))
                    if (hourlyList.size < p.hours) put("truncated", true)
                }
                is WeatherPeriod.RainOutlook -> {
                    put("start", p.start.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                    put("requestedHours", p.hours)
                    put("precipKind", p.precipKind.name.lowercase(Locale.ROOT))
                    put("rainQuestion", p.question.name.lowercase(Locale.ROOT))
                    put("willPrecip", hourlyList.indices.any { hourIsWet(hourlyList[it], p.precipKind) })
                }
                is WeatherPeriod.TrendOutlook -> {
                    put("start", p.start.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                    put("requestedHours", p.hours)
                    put("trend", p.direction.name.lowercase(Locale.ROOT))
                }
                WeatherPeriod.Now -> Unit
            }
        }
    }

    private fun currentJson(cur: CurrentWeather): JsonObject = buildJsonObject {
        put("temperature", cur.temperature)
        cur.feelsLike?.let { put("feelsLike", it) }
        cur.weatherCode?.let { put("weatherCode", it) }
        put("condition", cur.condition)
        cur.windMs?.let { put("windMs", it) }
        cur.windDirectionDeg?.let { put("windDirectionDeg", it) }
        cur.windDirectionDeg?.let { deg -> compass(deg)?.let { put("windDirection", it) } }
        cur.humidity?.let { put("humidity", it) }
        cur.pressureHpa?.let {
            put("pressureHpa", it)
            put("pressureMmHg", (it * 0.750062).roundToInt())
        }
        cur.cloudCover?.let { put("cloudCover", it) }
        cur.precipitationMm?.let { put("precipitationMm", it) }
        cur.isDay?.let { put("isDay", it) }
        cur.time?.let { put("time", it) }
    }

    private fun dayJson(day: DailyWeather, today: LocalDate): JsonObject = buildJsonObject {
        put("date", day.date.toString())
        put("weekday", weekdayName(day.date.dayOfWeek))
        put("dayOffset", java.time.temporal.ChronoUnit.DAYS.between(today, day.date).toInt())
        day.weatherCode?.let { put("weatherCode", it) }
        put("condition", day.condition)
        day.minTemp?.let { put("min", it) }
        day.maxTemp?.let { put("max", it) }
        day.feelsMin?.let { put("feelsMin", it) }
        day.feelsMax?.let { put("feelsMax", it) }
        day.precipitationChance?.let { put("precipitationChance", it) }
        day.precipitationSumMm?.let { put("precipitationSumMm", it) }
        day.windMaxMs?.let { put("windMaxMs", it) }
        day.windGustMaxMs?.let { put("windGustMaxMs", it) }
        day.windDirectionDeg?.let { put("windDirectionDeg", it) }
        day.windDirectionDeg?.let { deg -> compass(deg)?.let { put("windDirection", it) } }
        day.uvIndexMax?.let { put("uvIndexMax", it) }
        day.sunrise?.let { put("sunrise", it) }
        day.sunset?.let { put("sunset", it) }
    }

    private fun hourlyJson(point: HourlyPoint): JsonObject = buildJsonObject {
        put("time", point.time.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
        point.temperature?.let { put("temperature", it) }
        point.feelsLike?.let { put("feelsLike", it) }
        point.weatherCode?.let { put("weatherCode", it) }
        point.condition?.let { put("condition", it) }
        point.windMs?.let { put("windMs", it) }
        point.precipitationChance?.let { put("precipitationChance", it) }
        point.precipitationMm?.let { put("precipitationMm", it) }
    }

    // ------------------------------------------------------------------ helpers

    private fun findHourly(bundle: ForecastBundle, date: LocalDate, hour: Int): HourlyPoint? {
        val exact = bundle.hourly.firstOrNull { it.time == date.atTime(hour, 0) }
        if (exact != null) return exact
        return bundle.hourly
            .filter { it.time.toLocalDate() == date && it.temperature != null }
            .minByOrNull { abs(it.time.hour - hour) }
    }

    private fun periodLabel(
        period: WeatherPeriod,
        selected: List<Pair<Int, DailyWeather>>,
        today: LocalDate,
    ): String = when (period) {
        WeatherPeriod.Now -> "сейчас"
        is WeatherPeriod.Day -> when (period.offset) {
            0 -> "сегодня"
            1 -> "завтра"
            2 -> "послезавтра"
            else -> selected.firstOrNull()?.second?.let { "${weekdayInRu(it.date.dayOfWeek)}, ${dateLabel(it.date)}" }
                ?: "через ${period.offset} ${pluralDays(period.offset)}"
        }
        is WeatherPeriod.PartOfDay -> {
            val dayPart = when (period.offset) {
                0 -> "сегодня"
                1 -> "завтра"
                2 -> "послезавтра"
                else -> selected.firstOrNull()?.second?.let { weekdayInRu(it.date.dayOfWeek) } ?: "сегодня"
            }
            "$dayPart ${period.part.label}"
        }
        is WeatherPeriod.Range -> rangeLabel(period, selected.size)
        is WeatherPeriod.HourlyAt -> {
            val date = period.target.toLocalDate()
            val dayWord = when (date) {
                today -> "сегодня"
                today.plusDays(1) -> "завтра"
                today.plusDays(2) -> "послезавтра"
                else -> weekdayInRu(date.dayOfWeek)
            }
            "$dayWord в ${hourText(period.target)}"
        }
        is WeatherPeriod.HourlyRange -> hourlyRangePhrase(period, period.hours)
        is WeatherPeriod.RainOutlook -> {
            val noun = precipNoun(period.precipKind)
            when (period.question) {
                RainQuestion.YES_NO -> "$noun в ближайшие ${period.hours} ${pluralHours(period.hours)}"
                RainQuestion.TIMING -> "когда $noun"
                RainQuestion.WHEN_END -> "когда $noun закончится"
            }
        }
        is WeatherPeriod.TrendOutlook ->
            if (period.direction == TrendDirection.WARM) "когда потеплеет" else "когда похолодает"
    }

    private fun rangeLabel(period: WeatherPeriod, count: Int): String = when (period) {
        is WeatherPeriod.Range -> when (period.kind) {
            RangeKind.WEEKEND -> "на выходные"
            RangeKind.WEEK -> "на неделю"
            RangeKind.NEXT_WEEK -> "на следующую неделю"
            RangeKind.THIS_WEEK -> "на этой неделе"
            RangeKind.DAYS -> "на ${if (count > 0) count else period.days} ${pluralDays(if (count > 0) count else period.days)}"
        }
        else -> "сейчас"
    }

    private fun periodCode(period: WeatherPeriod): String = when (period) {
        WeatherPeriod.Now -> "now"
        is WeatherPeriod.Day -> when (period.offset) {
            0 -> "today"
            1 -> "tomorrow"
            2 -> "day_after_tomorrow"
            else -> "day"
        }
        is WeatherPeriod.PartOfDay -> {
            val dayCode = when (period.offset) {
                0 -> "today"
                1 -> "tomorrow"
                2 -> "day_after_tomorrow"
                else -> "day"
            }
            "${period.part.name.lowercase(Locale.ROOT)}_$dayCode"
        }
        is WeatherPeriod.Range -> when (period.kind) {
            RangeKind.WEEKEND -> "weekend"
            RangeKind.WEEK -> "week"
            RangeKind.NEXT_WEEK -> "next_week"
            RangeKind.THIS_WEEK -> "this_week"
            RangeKind.DAYS -> "range"
        }
        is WeatherPeriod.HourlyAt -> "hourly_at"
        is WeatherPeriod.HourlyRange -> "hourly_range"
        is WeatherPeriod.RainOutlook -> "rain_outlook"
        is WeatherPeriod.TrendOutlook -> "trend_outlook"
    }

    private fun cityWhere(place: Place): String =
        cityIn[place.name]?.let { "в $it" } ?: "в городе ${place.name}"

    private fun signed(value: Int): String = if (value > 0) "+$value" else value.toString()

    private fun tempRange(min: Int?, max: Int?): String? = when {
        min != null && max != null -> "${signed(min)}…${signed(max)}°"
        max != null -> "до ${signed(max)}°"
        min != null -> "от ${signed(min)}°"
        else -> null
    }

    private fun feelsRange(min: Int?, max: Int?): String? = when {
        min != null && max != null -> "${signed(min)}…${signed(max)}°"
        max != null -> "до ${signed(max)}°"
        min != null -> "от ${signed(min)}°"
        else -> null
    }

    private fun lowerFirst(text: String): String =
        if (text.isEmpty()) text else text.replaceFirstChar { it.lowercaseChar() }

    private fun monthGen(index: Int): String = monthsGen.getOrElse(index) { "" }

    private fun dateLabel(date: LocalDate): String = "${date.dayOfMonth} ${monthGen(date.monthValue - 1)}"

    private fun rangeDatesLabel(days: List<DailyWeather>): String {
        if (days.isEmpty()) return ""
        val first = days.first().date
        val last = days.last().date
        return when {
            first == last -> dateLabel(first)
            first.month == last.month && first.year == last.year ->
                "${first.dayOfMonth}–${last.dayOfMonth} ${monthGen(first.monthValue - 1)}"
            else -> "${dateLabel(first)} – ${dateLabel(last)}"
        }
    }

    private fun weekdayName(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "понедельник"
        DayOfWeek.TUESDAY -> "вторник"
        DayOfWeek.WEDNESDAY -> "среда"
        DayOfWeek.THURSDAY -> "четверг"
        DayOfWeek.FRIDAY -> "пятница"
        DayOfWeek.SATURDAY -> "суббота"
        DayOfWeek.SUNDAY -> "воскресенье"
    }

    private fun weekdayInRu(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "в понедельник"
        DayOfWeek.TUESDAY -> "во вторник"
        DayOfWeek.WEDNESDAY -> "в среду"
        DayOfWeek.THURSDAY -> "в четверг"
        DayOfWeek.FRIDAY -> "в пятницу"
        DayOfWeek.SATURDAY -> "в субботу"
        DayOfWeek.SUNDAY -> "в воскресенье"
    }

    private fun spokenDayPrefix(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "Сегодня"
        today.plusDays(1) -> "Завтра"
        today.plusDays(2) -> "Послезавтра"
        else -> weekdayInRu(date.dayOfWeek).replaceFirstChar { it.uppercaseChar() } + ", ${dateLabel(date)}"
    }

    private fun joinPrefixWhere(prefix: String, where: String): String =
        if (prefix.startsWith("В ") || prefix.startsWith("Во ")) "$prefix, $where" else "$prefix $where"

    private fun partSpokenPrefix(date: LocalDate, today: LocalDate, part: DayPart): String {
        val dayWord = when (date) {
            today -> "сегодня"
            today.plusDays(1) -> "завтра"
            today.plusDays(2) -> "послезавтра"
            else -> weekdayInRu(date.dayOfWeek)
        }
        return "$dayWord ${part.label}"
    }

    private fun compass(deg: Int?): String? {
        if (deg == null) return null
        val normalized = ((deg % 360) + 360) % 360
        val index = (((normalized + 22.5) / 45.0).toInt()) % 8
        return listOf("С", "СВ", "В", "ЮВ", "Ю", "ЮЗ", "З", "СЗ")[index]
    }

    private fun pluralDays(n: Int): String = when {
        n % 10 == 1 && n % 100 != 11 -> "день"
        n % 10 in 2..4 && n % 100 !in 12..14 -> "дня"
        else -> "дней"
    }

    private fun pluralHours(n: Int): String = when {
        n % 10 == 1 && n % 100 != 11 -> "час"
        n % 10 in 2..4 && n % 100 !in 12..14 -> "часа"
        else -> "часов"
    }

    private fun precipNoun(kind: PrecipKind): String = when (kind) {
        PrecipKind.RAIN -> "дождь"
        PrecipKind.SNOW -> "снег"
        PrecipKind.ANY -> "осадки"
    }

    // ----------------------------------------------------------------- widgets

    fun buildCurrentWidget(data: WidgetWeather, city: String): WidgetPayload.Card {
        val cur = data.current
        val lines = mutableListOf<String>()
        data.today?.let { today ->
            val parts = mutableListOf<String>()
            tempRange(today.minTemp, today.maxTemp)?.let { parts += it }
            today.precipitationChance?.let { parts += "осадки $it%" }
            if (parts.isNotEmpty()) lines += "Сегодня " + parts.joinToString(" · ")
        }
        val details = mutableListOf<String>()
        cur.windMs?.let {
            val direction = compass(cur.windDirectionDeg)?.let { d -> " ($d)" } ?: ""
            details += "Ветер $it м/с$direction"
        }
        cur.humidity?.let { details += "влажность $it%" }
        cur.pressureHpa?.let { details += "давление ${(it * 0.750062).roundToInt()} мм" }
        if (details.isNotEmpty()) lines += details.joinToString(" · ")

        val upcoming = if (data.hours.size > 1) data.hours.drop(1).take(4) else data.hours.take(4)
        if (upcoming.isNotEmpty()) {
            lines += upcoming.joinToString(" · ") { point ->
                "${hourText(point.time)} ${point.temperature?.let { "${signed(it)}°" } ?: "—"}"
            }
        }
        val wet = upcoming.filter {
            hourIsWet(it, PrecipKind.ANY) || (it.precipitationChance ?: 0) >= 30
        }
        if (wet.isNotEmpty()) {
            lines += "Осадки: " + wet.take(3).joinToString(" · ") { point ->
                hourText(point.time) + (point.precipitationChance?.let { " $it%" } ?: "")
            }
        } else if (data.hours.any { it.precipitationChance != null || it.precipitationMm != null }) {
            lines += "Ближайшие часы без осадков"
        }
        data.today?.let { today ->
            val sun = listOfNotNull(
                today.sunrise?.let { "восход ${timePart(it)}" },
                today.sunset?.let { "закат ${timePart(it)}" },
            ).joinToString(" · ")
            if (sun.isNotEmpty()) lines += sun.replaceFirstChar { it.uppercaseChar() }
        }
        val subtitle = cur.condition + (cur.feelsLike?.let { " · ощущается как ${signed(it)}°" } ?: "")
        return WidgetPayload.Card(
            title = "Погода · ${data.place.name}",
            value = "${signed(cur.temperature)}°",
            subtitle = subtitle,
            lines = lines.take(6),
            accent = widgetAccent(cur.weatherCode, cur.temperature),
            actions = listOf(widgetRefreshAction(city, null)),
            updatedAt = data.fetchedAt,
        )
    }

    fun buildTomorrowWidget(data: WidgetWeather, city: String): WidgetPayload {
        val day = data.tomorrow ?: return WidgetPayload.Empty("Нет прогноза на завтра")
        val lines = mutableListOf<String>()
        feelsRange(day.feelsMin, day.feelsMax)?.let { lines += "Ощущается как $it" }
        val precip = buildString {
            day.precipitationChance?.let { append("$it%") }
            day.precipitationSumMm?.takeIf { it >= 0.05 }?.let { sum ->
                if (isNotEmpty()) append(", ")
                append("${number(sum)} мм")
            }
        }
        if (precip.isNotEmpty()) lines += "Осадки: $precip"
        val wind = buildString {
            append("Ветер")
            day.windMaxMs?.let { append(" до $it м/с") }
            compass(day.windDirectionDeg)?.let { append(" ($it)") }
            day.windGustMaxMs?.let { append(", порывы до $it м/с") }
        }
        if (day.windMaxMs != null || day.windGustMaxMs != null || day.windDirectionDeg != null) {
            lines += wind
        }
        day.uvIndexMax?.let { lines += "УФ-индекс: ${number(it)}" }
        val sun = listOfNotNull(
            day.sunrise?.let { "восход ${timePart(it)}" },
            day.sunset?.let { "закат ${timePart(it)}" },
        ).joinToString(" · ")
        if (sun.isNotEmpty()) lines += sun.replaceFirstChar { it.uppercaseChar() }
        return WidgetPayload.Card(
            title = "Завтра · ${data.place.name}",
            value = tempRange(day.minTemp, day.maxTemp) ?: "—",
            subtitle = day.condition,
            lines = lines.take(6),
            accent = widgetAccent(day.weatherCode, day.maxTemp),
            actions = listOf(widgetRefreshAction(city, "завтра")),
            updatedAt = data.fetchedAt,
        )
    }

    fun buildHourlyWidget(data: WidgetWeather, city: String): WidgetPayload {
        val hours = data.hours.take(12)
        if (hours.isEmpty()) return WidgetPayload.Empty("Нет почасового прогноза")
        val first = hours.first()
        val base = first.time
        val lines = hours.map { point ->
            val time = hourDisplayLabel(point.time, base)
            val temp = point.temperature?.let { "${signed(it)}°" } ?: "—"
            val precip = point.precipitationChance?.let { ", осадки $it%" } ?: ""
            "$time — $temp, ${lowerFirst(point.condition ?: weatherText(point.weatherCode))}$precip"
        }
        val shown = minOf(hours.size, 8)
        val subtitle = "Ближайшие $shown ${pluralHours(shown)} · " +
            lowerFirst(first.condition ?: weatherText(first.weatherCode))
        return WidgetPayload.Card(
            title = "По часам · ${data.place.name}",
            value = first.temperature?.let { "${signed(it)}°" } ?: "—",
            subtitle = subtitle,
            lines = lines.take(8),
            accent = widgetAccent(first.weatherCode, first.temperature),
            actions = listOf(widgetRefreshAction(city, "по часам")),
            updatedAt = data.fetchedAt,
        )
    }

    private fun widgetRefreshAction(city: String, whenArg: String?): WidgetAction =
        WidgetAction(
            id = "refresh",
            label = "Обновить",
            tool = "weather.get",
            args = buildJsonObject {
                put("city", city)
                whenArg?.let { put("when", it) }
            },
        )

    private fun widgetAccent(code: Int?, temperature: Int?): WidgetAccent = when {
        precipitationKindOf(code) == PrecipKind.SNOW -> WidgetAccent.VIOLET
        precipitationKindOf(code) == PrecipKind.RAIN -> WidgetAccent.BLUE
        temperature != null && temperature <= -15 -> WidgetAccent.BLUE
        code == 0 -> WidgetAccent.AMBER
        code == 1 || code == 2 -> WidgetAccent.MINT
        temperature != null && temperature >= 25 -> WidgetAccent.AMBER
        else -> WidgetAccent.NEUTRAL
    }

    private fun number(value: Double): String {
        val rounded = Math.round(value * 10.0) / 10.0
        return if (abs(rounded - rounded.toLong()) < 1e-9) rounded.toLong().toString()
        else String.format(Locale.US, "%.1f", rounded).replace('.', ',')
    }

    private fun timePart(raw: String): String {
        val parsed = runCatching { LocalDateTime.parse(raw) }.getOrNull()
        return parsed?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: raw.substringAfter('T').take(5)
    }

    private fun formatIsoTime(raw: String): String {
        val parsed = runCatching { LocalDateTime.parse(raw) }.getOrNull() ?: return raw
        return "${parsed.dayOfMonth} ${monthGen(parsed.monthValue - 1)}, ${parsed.format(DateTimeFormatter.ofPattern("HH:mm"))}"
    }

    private fun joinWithAnd(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        2 -> "${items[0]} и ${items[1]}"
        else -> items.dropLast(1).joinToString(", ") + " и " + items.last()
    }
}
