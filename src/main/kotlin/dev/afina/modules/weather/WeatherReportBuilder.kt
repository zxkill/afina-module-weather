package dev.afina.modules.weather

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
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
        }

        val todayDay = dailyByDate[today] ?: bundle.daily.firstOrNull()
        val periodLabel = periodLabel(period, selected)
        val rangeLabel = rangeLabel(period, selected.size)

        val text: String
        val displayText: String
        val hourlyPoint: HourlyPoint?
        when {
            period is WeatherPeriod.Now -> {
                hourlyPoint = null
                text = buildNowText(bundle, where, todayDay)
                displayText = buildNowDisplay(bundle, where, todayDay)
            }
            period is WeatherPeriod.PartOfDay -> {
                val day = selected.first().second
                hourlyPoint = findHourly(bundle, day.date, period.part.hour)
                if (hourlyPoint?.temperature != null) {
                    text = buildPartText(where, period, day.date, today, hourlyPoint)
                    displayText = buildPartDisplay(place, period, day.date, today, hourlyPoint)
                } else {
                    val prefix = spokenDayPrefix(day.date, today)
                    text = buildSingleDayText(bundle, where, prefix, day, includeCurrent = false)
                    displayText = buildSingleDayDisplay(bundle, place, day, today, includeCurrent = false)
                }
            }
            period is WeatherPeriod.Range && selected.size >= 2 -> {
                hourlyPoint = null
                text = buildRangeText(where, rangeLabel, selected, today, clamped)
                displayText = buildRangeDisplay(where, rangeLabel, selected, today, clamped)
            }
            else -> {
                hourlyPoint = null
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

        val modelText = buildModelText(bundle, period, periodLabel, selected, today, hourlyPoint, clamped)
        val data = buildData(
            bundle, period, periodLabel, selected, todayDay, today, clamped, hourlyPoint,
        )
        return WeatherReport(text, displayText, modelText, data)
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

    private fun buildModelText(
        bundle: ForecastBundle,
        period: WeatherPeriod,
        periodLabel: String,
        selected: List<Pair<Int, DailyWeather>>,
        today: LocalDate,
        hourlyPoint: HourlyPoint?,
        clamped: Boolean,
    ): String {
        val place = bundle.place
        val sb = StringBuilder()
        sb.append("Погода Open-Meteo, город: ${place.name}")
        place.admin1?.takeIf { it.isNotBlank() && it != place.name }?.let { sb.append(", регион: $it") }
        place.country?.takeIf { it.isNotBlank() }?.let { sb.append(", страна: $it") }
        val updated = bundle.current.time?.let { formatIsoTime(it) } ?: "только что"
        sb.append("; часовой пояс: ${bundle.timezone}; запрос: $periodLabel; дата: $today (${weekdayName(today.dayOfWeek)}); обновлено: $updated.")
        if (clamped) sb.append(" Запрошенный срок больше 16 дней, показаны доступные дни.")
        val cur = bundle.current
        sb.append("\nСейчас: ${signed(cur.temperature)}°")
        cur.feelsLike?.let { sb.append(" (ощущается как ${signed(it)}°)") }
        sb.append(", ${lowerFirst(cur.condition)}")
        cur.windMs?.let { sb.append(", ветер $it м/с") }
        compass(cur.windDirectionDeg)?.let { sb.append(" ($it)") }
        cur.humidity?.let { sb.append(", влажность $it%") }
        cur.pressureHpa?.let { sb.append(", давление ${(it * 0.750062).roundToInt()} мм рт. ст.") }
        cur.cloudCover?.let { sb.append(", облачность $it%") }
        cur.precipitationMm?.let { sb.append(", осадки ${number(it)} мм") }
        sb.append(".")
        if (period is WeatherPeriod.PartOfDay && hourlyPoint != null) {
            sb.append("\n").append(partSpokenPrefix(selected.first().second.date, today, period.part))
                .append(": ${hourlyPoint.time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))}")
            hourlyPoint.temperature?.let { sb.append(", ${signed(it)}°") }
            hourlyPoint.feelsLike?.let { sb.append(" (ощущается как ${signed(it)}°)") }
            hourlyPoint.condition?.let { sb.append(", ${lowerFirst(it)}") }
            hourlyPoint.windMs?.let { sb.append(", ветер $it м/с") }
            hourlyPoint.precipitationChance?.let { sb.append(", вероятность осадков $it%") }
            sb.append(".")
        }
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
