package dev.afina.modules.weather

import dev.afina.core.integrations.ModuleManifests
import dev.afina.core.integrations.ModuleStorage
import dev.afina.core.integrations.ToolCallContext
import dev.afina.core.integrations.ToolManifest
import dev.afina.core.integrations.WidgetContext
import dev.afina.core.integrations.WidgetPayload
import dev.afina.core.integrations.WidgetSize
import dev.afina.core.model.AuthLevel
import dev.afina.core.model.AuthenticatedPrincipal
import dev.afina.core.model.CoreRequest
import dev.afina.core.model.InputType
import dev.afina.core.model.Role
import dev.afina.core.router.IntentRouter
import dev.afina.core.router.ModuleTrigger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.URLDecoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class WeatherPeriodParserTest {
    private val today = LocalDate.of(2026, 12, 14) // Monday

    @Test
    fun parsesNowTodayTomorrowAndAfterTomorrow() {
        assertEquals(WeatherPeriod.Now, WeatherPeriodParser.parse("", today))
        assertEquals(WeatherPeriod.Now, WeatherPeriodParser.parse("сейчас", today))
        assertEquals(WeatherPeriod.Now, WeatherPeriodParser.parse("now", today))
        assertEquals(WeatherPeriod.Now, WeatherPeriodParser.parse("какая погода сейчас", today))
        assertEquals(WeatherPeriod.Day(0), WeatherPeriodParser.parse("сегодня", today))
        assertEquals(WeatherPeriod.Day(0), WeatherPeriodParser.parse("today", today))
        assertEquals(WeatherPeriod.Day(1), WeatherPeriodParser.parse("завтра", today))
        assertEquals(WeatherPeriod.Day(1), WeatherPeriodParser.parse("какая погода завтра", today))
        assertEquals(WeatherPeriod.Day(1), WeatherPeriodParser.parse("tomorrow", today))
        assertEquals(WeatherPeriod.Day(2), WeatherPeriodParser.parse("послезавтра", today))
        assertEquals(WeatherPeriod.Day(2), WeatherPeriodParser.parse("day after tomorrow", today))
    }

    @Test
    fun parsesCombinedRanges() {
        assertEquals(WeatherPeriod.Range(0, 2), WeatherPeriodParser.parse("сегодня и завтра", today))
        assertEquals(WeatherPeriod.Range(1, 2), WeatherPeriodParser.parse("завтра и послезавтра", today))
        assertEquals(WeatherPeriod.Range(0, 3), WeatherPeriodParser.parse("сегодня и послезавтра", today))
    }

    @Test
    fun parsesWeekdaysAndPartsOfDay() {
        assertEquals(WeatherPeriod.Day(4), WeatherPeriodParser.parse("в пятницу", today))
        assertEquals(WeatherPeriod.Day(0), WeatherPeriodParser.parse("в понедельник", today))
        assertEquals(WeatherPeriod.Day(7), WeatherPeriodParser.parse("в следующий понедельник", today))
        assertEquals(WeatherPeriod.PartOfDay(1, DayPart.MORNING), WeatherPeriodParser.parse("завтра утром", today))
        assertEquals(WeatherPeriod.PartOfDay(0, DayPart.EVENING), WeatherPeriodParser.parse("сегодня вечером", today))
        assertEquals(WeatherPeriod.PartOfDay(0, DayPart.DAY), WeatherPeriodParser.parse("сегодня днём", today))
        assertEquals(WeatherPeriod.PartOfDay(1, DayPart.NIGHT), WeatherPeriodParser.parse("завтра ночью", today))
        assertEquals(WeatherPeriod.PartOfDay(4, DayPart.EVENING), WeatherPeriodParser.parse("в пятницу вечером", today))
    }

    @Test
    fun parsesDates() {
        assertEquals(WeatherPeriod.Day(6), WeatherPeriodParser.parse("20 декабря", today))
        assertEquals(WeatherPeriod.Day(6), WeatherPeriodParser.parse("20.12.2026", today))
        assertEquals(WeatherPeriod.Day(6), WeatherPeriodParser.parse("2026-12-20", today))
        assertEquals(WeatherPeriod.Day(6), WeatherPeriodParser.parse("20 декабря 2026", today))
        assertEquals(WeatherPeriod.Day(18), WeatherPeriodParser.parse("1 января", today))
    }

    @Test
    fun parsesWeekendsWeeksAndDayCounts() {
        assertEquals(WeatherPeriod.Range(5, 2, RangeKind.WEEKEND), WeatherPeriodParser.parse("на выходные", today))
        assertEquals(
            WeatherPeriod.Range(0, 2, RangeKind.WEEKEND),
            WeatherPeriodParser.parse("на выходные", LocalDate.of(2026, 12, 19)), // Saturday
        )
        assertEquals(
            WeatherPeriod.Range(0, 1, RangeKind.WEEKEND),
            WeatherPeriodParser.parse("на выходные", LocalDate.of(2026, 12, 20)), // Sunday
        )
        assertEquals(WeatherPeriod.Range(0, 7, RangeKind.WEEK), WeatherPeriodParser.parse("на неделю", today))
        assertEquals(WeatherPeriod.Range(0, 7, RangeKind.WEEK), WeatherPeriodParser.parse("week", today))
        assertEquals(WeatherPeriod.Range(7, 7, RangeKind.NEXT_WEEK), WeatherPeriodParser.parse("на следующую неделю", today))
        assertEquals(WeatherPeriod.Range(0, 7, RangeKind.THIS_WEEK), WeatherPeriodParser.parse("на этой неделе", today))
        assertEquals(WeatherPeriod.Range(0, 3), WeatherPeriodParser.parse("на 3 дня", today))
        assertEquals(WeatherPeriod.Range(0, 3), WeatherPeriodParser.parse("на три дня", today))
        assertEquals(WeatherPeriod.Range(0, 5), WeatherPeriodParser.parse("на 5 дней", today))
        assertEquals(WeatherPeriod.Range(0, 7), WeatherPeriodParser.parse("на 7 дней", today))
        assertEquals(WeatherPeriod.Range(0, 14), WeatherPeriodParser.parse("на две недели", today))
        assertEquals(WeatherPeriod.Day(5), WeatherPeriodParser.parse("через 5 дней", today))
        assertEquals(WeatherPeriod.Day(3), WeatherPeriodParser.parse("через три дня", today))
        assertEquals(WeatherPeriod.Day(0), WeatherPeriodParser.parse("на день", today))
        assertEquals(WeatherPeriod.Range(0, 30), WeatherPeriodParser.parse("на месяц", today))
        assertEquals(WeatherPeriod.Range(0, 7), WeatherPeriodParser.parse("7d", today))
        assertEquals(WeatherPeriod.Range(0, 3), WeatherPeriodParser.parse("3 days", today))
        assertEquals(WeatherPeriod.Day(30), WeatherPeriodParser.parse("через месяц", today))
    }

    @Test
    fun parsesHourlyTimesAndRanges() {
        val now = today.atTime(14, 0)
        val nowHour = today.atTime(14, 0)
        assertEquals(WeatherPeriod.HourlyAt(now.plusHours(1)), WeatherPeriodParser.parse("через час", now))
        assertEquals(WeatherPeriod.HourlyAt(now.plusHours(2)), WeatherPeriodParser.parse("через 2 часа", now))
        assertEquals(WeatherPeriod.HourlyAt(now.plusHours(5)), WeatherPeriodParser.parse("через 5 часов", now))
        assertEquals(WeatherPeriod.HourlyAt(today.atTime(18, 0)), WeatherPeriodParser.parse("сегодня в 18:00", now))
        assertEquals(WeatherPeriod.HourlyAt(today.atTime(18, 0)), WeatherPeriodParser.parse("сегодня в 18", now))
        assertEquals(WeatherPeriod.HourlyAt(today.atTime(20, 0)), WeatherPeriodParser.parse("сегодня в 8 вечера", now))
        assertEquals(
            WeatherPeriod.HourlyAt(today.plusDays(1).atTime(9, 0)),
            WeatherPeriodParser.parse("в 9 утра", now),
        )
        assertEquals(
            WeatherPeriod.HourlyAt(today.plusDays(1).atTime(9, 0)),
            WeatherPeriodParser.parse("завтра в 9 утра", now),
        )
        assertEquals(
            WeatherPeriod.HourlyAt(today.plusDays(4).atTime(18, 0)),
            WeatherPeriodParser.parse("в пятницу в 18:00", now),
        )

        assertEquals(WeatherPeriod.HourlyRange(nowHour, 12, HourlyRangeKind.HOURLY), WeatherPeriodParser.parse("по часам", now))
        assertEquals(WeatherPeriod.HourlyRange(nowHour, 10, HourlyRangeKind.TODAY), WeatherPeriodParser.parse("на сегодня по часам", now))
        assertEquals(
            WeatherPeriod.HourlyRange(today.plusDays(1).atStartOfDay(), 24, HourlyRangeKind.TOMORROW),
            WeatherPeriodParser.parse("на завтра по часам", now),
        )
        assertEquals(WeatherPeriod.HourlyRange(nowHour, 3, HourlyRangeKind.HOURS), WeatherPeriodParser.parse("на ближайшие 3 часа", now))
        assertEquals(WeatherPeriod.HourlyRange(nowHour, 12, HourlyRangeKind.HOURS), WeatherPeriodParser.parse("погода на 12 часов", now))
    }

    @Test
    fun parsesPrecipitationQuestions() {
        val now = today.atTime(14, 0)
        val nowHour = today.atTime(14, 0)
        assertEquals(
            WeatherPeriod.RainOutlook(nowHour, 2, PrecipKind.RAIN, RainQuestion.YES_NO),
            WeatherPeriodParser.parse("будет ли дождь в ближайшие 2 часа", now),
        )
        assertEquals(
            WeatherPeriod.RainOutlook(nowHour, 1, PrecipKind.RAIN, RainQuestion.YES_NO),
            WeatherPeriodParser.parse("будет ли дождь в ближайший час", now),
        )
        assertEquals(
            WeatherPeriod.RainOutlook(nowHour, 12, PrecipKind.RAIN, RainQuestion.WHEN_END),
            WeatherPeriodParser.parse("когда дождь закончится", now),
        )
        assertEquals(
            WeatherPeriod.RainOutlook(nowHour, 12, PrecipKind.RAIN, RainQuestion.TIMING),
            WeatherPeriodParser.parse("когда будет дождь", now),
        )
        assertEquals(
            WeatherPeriod.RainOutlook(nowHour, 12, PrecipKind.SNOW, RainQuestion.WHEN_END),
            WeatherPeriodParser.parse("когда снег закончится", now),
        )
    }

    @Test
    fun parsesTemperatureTrends() {
        val now = today.atTime(14, 0)
        val nowHour = today.atTime(14, 0)
        assertEquals(
            WeatherPeriod.TrendOutlook(nowHour, 12, TrendDirection.WARM),
            WeatherPeriodParser.parse("когда потеплеет", now),
        )
        assertEquals(
            WeatherPeriod.TrendOutlook(nowHour, 12, TrendDirection.COLD),
            WeatherPeriodParser.parse("когда похолодает", now),
        )
    }

    @Test
    fun unknownTextReturnsNull() {
        assertEquals(null, WeatherPeriodParser.parse("абракадабра", today))
    }
}

class WeatherSkillTest {
    private val zone = ZoneId.of("Asia/Yekaterinburg")
    private val today = LocalDate.of(2026, 12, 14)
    private var now = Instant.parse("2026-12-14T09:00:00Z").toEpochMilli() // 14:00 local
    private val api = FakeOpenMeteo(today)
    private val skill = WeatherSkill({ now }, api::fetchJson)

    @Test
    fun buildsCurrentWeatherReport() = runBlocking {
        val report = skill.report("Магнитогорск", WeatherPeriod.Now, zone)
        assertTrue(report.text, report.text.startsWith("Сейчас в Магнитогорске +5°, ощущается как +2°. Пасмурно"))
        assertTrue(report.text.contains("Сегодня +1…+7°"))
        assertTrue(report.text.contains("вероятность осадков 20%"))
        assertTrue(report.displayText.contains("Влажность 78%") || report.displayText.contains("влажность 78%"))
        assertTrue(report.displayText.contains("Сегодня, 14 декабря, Магнитогорск:"))
        assertTrue(report.modelText.contains("Погода Open-Meteo, город: Магнитогорск"))
        val data = report.data
        assertEquals("Магнитогорск", data["city"]?.jsonPrimitive?.content)
        assertEquals("now", data["when"]?.jsonPrimitive?.content)
        assertEquals(5, data["temperature"]?.jsonPrimitive?.content?.toInt())
        assertEquals(1, data["minToday"]?.jsonPrimitive?.content?.toInt())
        assertEquals(7, data["maxToday"]?.jsonPrimitive?.content?.toInt())
        assertEquals(20, data["precipitationChance"]?.jsonPrimitive?.content?.toInt())
    }

    @Test
    fun buildsSingleDayAndPartOfDayReports() = runBlocking {
        val tomorrow = skill.report("Магнитогорск", WeatherPeriod.Day(1), zone)
        assertTrue(tomorrow.text, tomorrow.text.startsWith("Завтра в Магнитогорске:"))
        assertTrue(tomorrow.displayText.contains("Завтра, 15 декабря, Магнитогорск:"))
        assertEquals("tomorrow", tomorrow.data["when"]?.jsonPrimitive?.content)
        assertEquals(1, (tomorrow.data["days"] as JsonArray).size)

        val after = skill.report("Магнитогорск", WeatherPeriod.Day(2), zone)
        assertTrue(after.text, after.text.startsWith("Послезавтра в Магнитогорске:"))

        val morning = skill.report("Магнитогорск", WeatherPeriod.PartOfDay(1, DayPart.MORNING), zone)
        assertTrue(morning.text, morning.text.startsWith("Завтра утром в Магнитогорске -2°, ощущается как -4°"))
        assertTrue(morning.text.contains("Преимущественно ясно"))
        assertTrue(morning.text.contains("ветер 2 м/с"))
        assertTrue(morning.text.contains("вероятность осадков 10%"))
        assertTrue(morning.displayText.contains("Завтра утром, 15 декабря, Магнитогорск:"))
        assertEquals("morning_tomorrow", morning.data["when"]?.jsonPrimitive?.content)
        assertNotNull(morning.data["hourly"])
    }

    @Test
    fun buildsMultiDayForecastWithSpokenSummaryAndScreenList() = runBlocking {
        val week = skill.report("Магнитогорск", WeatherPeriod.Range(0, 7, RangeKind.WEEK), zone)
        assertTrue(week.text, week.text.contains("Прогноз в Магнитогорске на неделю (14–20 декабря): от -5° до +7°"))
        assertTrue(week.text.contains("Осадки вероятны"))
        assertTrue(week.text.contains("Подробный прогноз на экране."))
        assertTrue(week.displayText.contains("Прогноз в Магнитогорске на неделю (14–20 декабря):"))
        assertEquals(7, week.displayText.lines().count { it.startsWith("• ") })
        assertEquals(7, (week.data["days"] as JsonArray).size)
        assertEquals("week", week.data["when"]?.jsonPrimitive?.content)
        assertTrue(week.modelText.contains("2026-12-15 (вторник)"))

        val weekend = skill.report("Магнитогорск", WeatherPeriod.Range(5, 2, RangeKind.WEEKEND), zone)
        assertTrue(weekend.text, weekend.text.startsWith("На выходные в Магнитогорске: в субботу"))
        assertTrue(weekend.text.contains("в воскресенье"))
        assertEquals(2, weekend.displayText.lines().count { it.startsWith("• ") })
    }

    @Test
    fun buildsHourlyPointAndHourlyRangeReports() = runBlocking {
        val evening = skill.report("Магнитогорск", WeatherPeriod.HourlyAt(today.atTime(18, 0)), zone)
        assertTrue(evening.text, evening.text.startsWith("Сегодня в 18:00 в Магнитогорске +4°"))
        assertTrue(evening.text.contains("ощущается как +3°"))
        assertTrue(evening.text.contains("Небольшой дождь"))
        assertTrue(evening.text.contains("ветер 4 м/с"))
        assertTrue(evening.text.contains("вероятность осадков 70%"))
        assertTrue(evening.text.contains("осадки 1,5 мм"))
        assertTrue(evening.displayText.contains("Сегодня, 14 декабря, 18:00, Магнитогорск:"))
        assertEquals("hourly_at", evening.data["when"]?.jsonPrimitive?.content)
        assertNotNull(evening.data["hourly"])
        assertTrue(evening.modelText.contains("18:00 (сегодня, 2026-12-14)"))

        val range = skill.report(
            "Магнитогорск",
            WeatherPeriod.HourlyRange(today.atTime(14, 0), 3, HourlyRangeKind.HOURS),
            zone,
        )
        assertTrue(range.text, range.text.startsWith("Почасовой прогноз в Магнитогорске на ближайшие 3 часа:"))
        assertTrue(range.displayText.startsWith("Почасовой прогноз в Магнитогорске на ближайшие 3 часа"))
        assertEquals(3, range.displayText.lines().count { it.startsWith("• ") })
        assertEquals(3, (range.data["hours"] as JsonArray).size)
        assertEquals("hourly_range", range.data["when"]?.jsonPrimitive?.content)

        try {
            skill.report("Магнитогорск", WeatherPeriod.HourlyAt(today.plusDays(20).atTime(10, 0)), zone)
            fail("expected out_of_range")
        } catch (e: WeatherPeriodException) {
            assertEquals("out_of_range", e.code)
        }
    }

    @Test
    fun answersRainQuestionsAndWarmingTrends() = runBlocking {
        val dry = skill.report(
            "Магнитогорск",
            WeatherPeriod.RainOutlook(today.atTime(14, 0), 2, PrecipKind.RAIN, RainQuestion.YES_NO),
            zone,
        )
        assertEquals("Нет, в ближайшие 2 часа в Магнитогорске дождя не ожидается.", dry.text)

        val later = skill.report(
            "Магнитогорск",
            WeatherPeriod.RainOutlook(today.atTime(14, 0), 6, PrecipKind.RAIN, RainQuestion.YES_NO),
            zone,
        )
        assertTrue(later.text, later.text.startsWith("Да, дождь ожидается около 18:00"))
        assertTrue(later.text.contains("вероятность до 70%"))
        assertEquals("false", dry.data["willPrecip"]?.jsonPrimitive?.content)
        assertEquals("true", later.data["willPrecip"]?.jsonPrimitive?.content)

        val end = skill.report(
            "Магнитогорск",
            WeatherPeriod.RainOutlook(today.atTime(14, 0), 12, PrecipKind.RAIN, RainQuestion.WHEN_END),
            zone,
        )
        assertTrue(
            end.text,
            end.text.startsWith("Сейчас дождя нет. Ближайший дождь ожидается около 18:00 и закончится около 20:00."),
        )

        now = Instant.parse("2026-12-14T13:00:00Z").toEpochMilli() // 18:00 local
        val raining = skill.report(
            "Магнитогорск",
            WeatherPeriod.RainOutlook(today.atTime(18, 0), 12, PrecipKind.RAIN, RainQuestion.WHEN_END),
            zone,
        )
        assertEquals("Сейчас идёт дождь, он закончится около 20:00.", raining.text)

        now = Instant.parse("2026-12-14T09:00:00Z").toEpochMilli() // 14:00 local
        val warm = skill.report(
            "Магнитогорск",
            WeatherPeriod.TrendOutlook(today.atTime(14, 0), 12, TrendDirection.WARM),
            zone,
        )
        assertTrue(warm.text, warm.text.startsWith("В Магнитогорске в ближайшие 12 часов:"))
        assertTrue(warm.text.contains("к 17:00 потеплеет до +8° (сейчас +5°)."))

        val cold = skill.report(
            "Магнитогорск",
            WeatherPeriod.TrendOutlook(today.atTime(14, 0), 12, TrendDirection.COLD),
            zone,
        )
        assertTrue(cold.text, cold.text.contains("к 20:00 похолодает до +2° (сейчас +5°)."))
    }

    @Test
    fun clampsLongRangesAndRejectsOutOfRangeDays() = runBlocking {
        val long = skill.report("Магнитогорск", WeatherPeriod.Range(0, 30), zone)
        assertEquals(16, (long.data["days"] as JsonArray).size)
        assertEquals("true", long.data["clamped"]?.jsonPrimitive?.content)
        assertTrue(long.text.contains("максимум на 16 дней"))
        assertTrue(long.displayText.contains("максимум на 16 дней"))

        try {
            skill.report("Магнитогорск", WeatherPeriod.Day(16), zone)
            fail("expected out_of_range")
        } catch (e: WeatherPeriodException) {
            assertEquals("out_of_range", e.code)
        }
        try {
            skill.report("Магнитогорск", WeatherPeriod.Day(-1), zone)
            fail("expected out_of_range")
        } catch (e: WeatherPeriodException) {
            assertEquals("out_of_range", e.code)
        }
    }

    @Test
    fun resolvesInflectedCityNamesAndAliases() = runBlocking {
        val moscow = skill.report("в Москве", WeatherPeriod.Now, zone)
        assertEquals("Москва", moscow.data["city"]?.jsonPrimitive?.content)
        assertTrue(moscow.text.contains("в Москве"))
        assertEquals("Москва", api.places["москва"]?.name)

        val spb = skill.report("Питер", WeatherPeriod.Now, zone)
        assertEquals("Санкт-Петербург", spb.data["city"]?.jsonPrimitive?.content)
        assertTrue(spb.text.contains("в Санкт-Петербурге"))
    }

    @Test
    fun unknownCityFailsWithCityNotFound() = runBlocking {
        try {
            skill.report("Атлантида", WeatherPeriod.Now, zone)
            fail("expected city_not_found")
        } catch (e: CityNotFoundException) {
            assertEquals("Атлантида", e.query)
        }
    }

    @Test
    fun cachesForecastAndFallsBackToStaleDataOnNetworkError() = runBlocking {
        val callsBefore = api.forecastCalls
        skill.report("Казань", WeatherPeriod.Now, zone)
        skill.report("Казань", WeatherPeriod.Day(1), zone)
        assertEquals(callsBefore + 1, api.forecastCalls)

        now += 11 * 60_000L
        api.failForecast = true
        val stale = skill.report("Казань", WeatherPeriod.Now, zone)
        assertEquals("Казань", stale.data["city"]?.jsonPrimitive?.content)
        assertTrue(api.forecastCalls >= callsBefore + 2)
    }
}

class WeatherModuleTest {
    private val manifestText = File("manifest.json").readText(Charsets.UTF_8)
    private val manifest = ModuleManifests.parse(manifestText)
    private val zone = "Asia/Yekaterinburg"
    private val today = LocalDate.of(2026, 12, 14)
    private var now = Instant.parse("2026-12-14T09:00:00Z").toEpochMilli()
    private val api = FakeOpenMeteo(today)
    private val module = WeatherModule(
        WeatherSkill({ now }, api::fetchJson),
        manifest,
        { now },
    )

    private fun context(
        content: String,
        args: JsonObject = buildJsonObject { },
        settings: JsonObject? = null,
        intent: String? = null,
    ): ToolCallContext {
        val principal = AuthenticatedPrincipal(
            deviceId = "test-device",
            userId = "test-user",
            role = Role.ADMIN,
            authLevel = AuthLevel.USER,
            tokenKind = "user",
            tokenExpiresAt = Long.MAX_VALUE,
        )
        val request = CoreRequest(
            requestId = "req-1",
            correlationId = "req-1",
            sessionId = null,
            deviceId = "test-device",
            principal = principal,
            speakerIdentity = null,
            authenticationLevel = AuthLevel.USER,
            effectiveUserId = "test-user",
            inputType = InputType.TEXT,
            content = content,
            timestamp = now,
            locale = "ru-RU",
            timezone = zone,
            origin = "test",
            capabilities = emptySet(),
            executionDeadline = Long.MAX_VALUE,
        )
        return ToolCallContext(
            requestId = "req-1",
            principal = principal,
            userId = "test-user",
            deviceId = "test-device",
            request = request,
            sessionId = null,
            args = args,
            intent = intent,
            settings = settings,
        )
    }

    private val tool = ToolManifest(name = "weather.get")

    @Test
    fun triggerLikeCallUsesWhenParamAndDefaultCity() = runBlocking {
        val result = module.execute(
            context(
                content = "какая погода завтра?",
                args = buildJsonObject { put("when", "завтра") },
                intent = "weather.tomorrow",
            ),
            tool,
        )
        assertTrue(result.ok)
        assertTrue(result.text, result.text.startsWith("Завтра в Магнитогорске:"))
        assertEquals("tomorrow", result.data?.jsonObject?.get("when")?.jsonPrimitive?.content)
        assertTrue(result.displayText?.contains("Завтра, 15 декабря, Магнитогорск:") == true)
        assertTrue(result.modelText?.contains("Погода Open-Meteo") == true)
    }

    @Test
    fun agentLikeCallAcceptsCityInAnyCaseAndWeekday() = runBlocking {
        val result = module.execute(
            context(
                content = "Какая погода будет в Москве в пятницу?",
                args = buildJsonObject {
                    put("city", "в Москве")
                    put("when", "в пятницу")
                },
            ),
            tool,
        )
        assertTrue(result.ok)
        assertTrue(result.text, result.text.startsWith("В пятницу, 18 декабря, в Москве:"))
        val data = result.data?.jsonObject
        assertEquals("Москва", data?.get("city")?.jsonPrimitive?.content)
        assertEquals("day", data?.get("when")?.jsonPrimitive?.content)
        assertEquals("4", data?.get("dayOffset")?.jsonPrimitive?.content)
    }

    @Test
    fun missingWhenFallsBackToRawRequestAndSettingsCity() = runBlocking {
        val result = module.execute(
            context(
                content = "покажи погоду на неделю",
                settings = buildJsonObject { put("city", "Казань") },
            ),
            tool,
        )
        assertTrue(result.ok)
        assertTrue(result.text, result.text.startsWith("Прогноз в Казани на неделю"))
        assertEquals("Казань", result.data?.jsonObject?.get("city")?.jsonPrimitive?.content)
        assertEquals("week", result.data?.jsonObject?.get("when")?.jsonPrimitive?.content)
    }

    @Test
    fun rawRequestDateFallbackAndLegacyToolNameWork() = runBlocking {
        val result = module.execute(
            context(
                content = "какая погода в Москве послезавтра?",
                args = buildJsonObject { put("city", "Москва") },
            ),
            ToolManifest(name = "weather_now"),
        )
        assertTrue(result.ok)
        assertTrue(result.text, result.text.startsWith("Послезавтра в Москве:"))
        assertEquals("day_after_tomorrow", result.data?.jsonObject?.get("when")?.jsonPrimitive?.content)
    }

    @Test
    fun hourlyAndRainCallsWorkThroughTheModuleTool() = runBlocking {
        val hourly = module.execute(
            context(
                content = "Какая погода в Москве через 2 часа?",
                args = buildJsonObject {
                    put("city", "Москва")
                    put("when", "через 2 часа")
                },
            ),
            tool,
        )
        assertTrue(hourly.text, hourly.ok)
        assertTrue(hourly.text, hourly.text.startsWith("Сегодня в 16:00 в Москве"))
        assertEquals("hourly_at", hourly.data?.jsonObject?.get("when")?.jsonPrimitive?.content)

        val rain = module.execute(
            context(
                content = "Будет ли дождь в Москве в ближайшие 2 часа?",
                args = buildJsonObject {
                    put("city", "Москва")
                    put("when", "будет ли дождь в ближайшие 2 часа")
                },
            ),
            tool,
        )
        assertTrue(rain.text, rain.ok)
        assertEquals("Нет, в ближайшие 2 часа в Москве дождя не ожидается.", rain.text)
        assertEquals("rain_outlook", rain.data?.jsonObject?.get("when")?.jsonPrimitive?.content)
    }

    @Test
    fun widgetsRenderNewCards() = runBlocking {
        val original = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Yekaterinburg"))
            val current = module.widgetProvider("weather.current")!!
                .render(widgetContext("weather.current", moduleSettings = buildJsonObject { put("city", "Казань") }))
            assertTrue(current is WidgetPayload.Card)
            current as WidgetPayload.Card
            assertEquals("Погода · Казань", current.title)
            assertEquals("+5°", current.value)
            assertTrue(current.subtitle?.startsWith("Пасмурно") == true)
            assertTrue(current.lines.any { it.startsWith("Сегодня +1…+7°") })
            assertTrue(current.lines.any { it.contains("Ветер 3 м/с (ЮЗ)") })
            assertEquals("weather.get", current.actions.single().tool)
            assertEquals("Казань", current.actions.single().args["city"]?.jsonPrimitive?.content)

            val tomorrow = module.widgetProvider("weather.tomorrow")!!
                .render(widgetContext("weather.tomorrow", moduleSettings = buildJsonObject { put("city", "Казань") }))
            assertTrue(tomorrow is WidgetPayload.Card)
            tomorrow as WidgetPayload.Card
            assertEquals("Завтра · Казань", tomorrow.title)
            assertEquals("0…+6°", tomorrow.value)
            assertTrue(tomorrow.lines.any { it.startsWith("Осадки:") })

            val hourly = module.widgetProvider("weather.hourly")!!
                .render(widgetContext("weather.hourly", moduleSettings = buildJsonObject { put("city", "Казань") }))
            assertTrue(hourly is WidgetPayload.Card)
            hourly as WidgetPayload.Card
            assertEquals("По часам · Казань", hourly.title)
            assertEquals("+5°", hourly.value)
            assertTrue(hourly.lines.any { it.startsWith("18:00 — +4°, небольшой дождь, осадки 70%") })

            assertEquals(null, module.widgetProvider("weather.other"))
        } finally {
            java.util.TimeZone.setDefault(original)
        }
    }

    private fun widgetContext(
        widgetId: String,
        settings: JsonObject = buildJsonObject { },
        moduleSettings: JsonObject = buildJsonObject { },
    ): WidgetContext = WidgetContext(
        moduleId = "weather",
        widgetId = widgetId,
        instanceId = "test-instance",
        userId = "test-user",
        size = WidgetSize.MEDIUM,
        settings = settings,
        moduleSettings = moduleSettings,
        secrets = buildJsonObject { },
        locale = "ru-RU",
        storage = object : ModuleStorage {
            private val values = mutableMapOf<String, String>()
            override fun getString(key: String): String? = values[key]
            override fun putString(key: String, value: String) {
                values[key] = value
            }
            override fun remove(key: String) {
                values.remove(key)
            }
            override fun file(name: String): File =
                File(System.getProperty("java.io.tmpdir"), "afina-weather-test-$name")
        },
    )

    @Test
    fun invalidPeriodAndUnknownCityReturnActionableErrors() = runBlocking {
        val badPeriod = module.execute(
            context(
                content = "погода",
                args = buildJsonObject { put("when", "непонятный срок") },
            ),
            tool,
        )
        assertFalse(badPeriod.ok)
        assertEquals("invalid_args", badPeriod.errorCode)
        assertTrue(badPeriod.text.contains("Не понял срок"))

        val badCity = module.execute(
            context(
                content = "погода в Атлантиде",
                args = buildJsonObject { put("city", "Атлантида") },
            ),
            tool,
        )
        assertFalse(badCity.ok)
        assertEquals("city_not_found", badCity.errorCode)
        assertTrue(badCity.text.contains("Не нашёл город"))

        val tooFar = module.execute(
            context(
                content = "погода через 20 дней",
                args = buildJsonObject { put("when", "через 20 дней") },
            ),
            tool,
        )
        assertFalse(tooFar.ok)
        assertEquals("out_of_range", tooFar.errorCode)
        assertTrue(tooFar.text.contains("максимум на 16 дней"))

        val unknown = module.execute(context("погода"), ToolManifest(name = "weather.unknown"))
        assertFalse(unknown.ok)
        assertEquals("unknown_tool", unknown.errorCode)
    }
}

class WeatherManifestTest {
    private val manifestText = File("manifest.json").readText(Charsets.UTF_8)
    private val root = ModuleManifests.json.parseToJsonElement(manifestText).jsonObject

    @Test
    fun manifestDeclaresAgentToolSettingsWidgetsAndExactTriggers() {
        assertEquals("weather", root["id"]?.jsonPrimitive?.content)
        assertEquals("0.4.0", root["version"]?.jsonPrimitive?.content)
        assertEquals("0.7.21", root["minServerVersion"]?.jsonPrimitive?.content)
        val tools = root["tools"] as JsonArray
        assertEquals(1, tools.size)
        val tool = tools.single().jsonObject
        assertEquals("weather.get", tool["name"]?.jsonPrimitive?.content)
        assertEquals("never", tool["confirmation"]?.jsonPrimitive?.content)
        val properties = tool["args"]?.jsonObject?.get("properties")?.jsonObject
        assertNotNull(properties?.get("city"))
        assertNotNull(properties?.get("when"))
        assertTrue(tool["args"]?.jsonObject?.get("required") == null ||
            (tool["args"]?.jsonObject?.get("required") as JsonArray).isEmpty())

        val intents = root["intents"]?.jsonObject.orEmpty()
        assertTrue(intents.isNotEmpty())
        for ((intent, target) in intents) {
            assertEquals("intent $intent", "weather.get", target.jsonPrimitive.content)
        }
        val triggers = root["triggers"] as JsonArray
        assertTrue(triggers.size >= 15)
        val seen = mutableMapOf<String, String>()
        val triggerIntents = mutableSetOf<String>()
        for (element in triggers) {
            val trigger = element.jsonObject
            val intent = trigger["intent"]?.jsonPrimitive?.content.orEmpty()
            assertTrue("duplicate trigger intent $intent", triggerIntents.add(intent))
            assertTrue("unknown intent $intent", intents.containsKey(intent))
            assertEquals("exact", trigger["match"]?.jsonPrimitive?.content)
            val whenParam = trigger["params"]?.jsonObject?.get("when")?.jsonPrimitive?.content
            assertTrue("missing when for $intent", !whenParam.isNullOrBlank())
            val phrases = trigger["phrases"] as JsonArray
            assertTrue(phrases.isNotEmpty())
            for (phraseElement in phrases) {
                val raw = phraseElement.jsonPrimitive.content
                val phrase = raw.lowercase(Locale("ru", "RU")).replace('ё', 'е')
                assertEquals("phrase must be normalized: $raw", phrase, raw)
                assertTrue("repeat: $raw", seen.put(phrase, intent) == null)
            }
        }
        val widgets = root["widgets"] as JsonArray
        assertTrue(widgets.size >= 3)
        for (element in widgets) {
            val widget = element.jsonObject
            assertEquals("weather.get", widget["tool"]?.jsonPrimitive?.content)
            assertEquals("true", widget["provider"]?.jsonPrimitive?.content)
            assertNotNull(widget["settings"]?.jsonObject?.get("properties")?.jsonObject?.get("city"))
        }
        assertNotNull(root["settings"]?.jsonObject?.get("properties")?.jsonObject?.get("city"))

        val parsed = ModuleManifests.parse(manifestText).copy(dexSha256 = "0".repeat(64))
        val validation = ModuleManifests.validate(parsed)
        assertTrue(validation.errors.toString(), validation.ok)
    }

    @Test
    fun exactTriggersRouteToWeatherAndLeaveFreeFormToAgent() {
        val manifest = ModuleManifests.parse(manifestText)
        val router = IntentRouter()
        router.updateTriggers(manifest.triggers.map {
            ModuleTrigger(manifest.id, it.intent, it.phrases, it.params, exact = true)
        })
        for (trigger in manifest.triggers) {
            for (phrase in trigger.phrases) {
                val routed = router.route(phrase, ZoneId.of("Asia/Yekaterinburg"))
                assertEquals(phrase, trigger.intent, routed.intent)
                assertEquals(phrase, "weather", routed.skillId)
                assertEquals(phrase, trigger.params["when"], routed.params["when"])
            }
        }
        val plain = router.route("Пожалуйста какая сегодня погода?", ZoneId.of("Asia/Yekaterinburg"))
        assertEquals("weather.today", plain.intent)

        val outdoor = router.route("Какая температура на улице?", ZoneId.of("Asia/Yekaterinburg"))
        assertEquals("weather.now", outdoor.intent)

        for (freeForm in listOf(
            "какая погода в Москве в пятницу",
            "погода на завтра в Казани",
            "скажи, будет ли дождь в Сочи через три дня",
            "нужна ли куртка завтра в Екатеринбурге",
        )) {
            val routed = router.route(freeForm, ZoneId.of("Asia/Yekaterinburg"))
            assertTrue(
                "free-form '$freeForm' unexpectedly matched ${routed.intent}",
                routed.skillId != "weather",
            )
        }
    }
}

private class FakeOpenMeteo(private val today: LocalDate) {
    val places = mutableMapOf(
        "москва" to Place("Москва", 55.7558, 37.6173, "Россия", "Москва"),
        "санкт-петербург" to Place("Санкт-Петербург", 59.9343, 30.3351, "Россия", "Санкт-Петербург"),
        "казань" to Place("Казань", 55.7963, 49.1088, "Россия", "Татарстан"),
        "сочи" to Place("Сочи", 43.5855, 39.7231, "Россия", "Краснодарский край"),
    )
    var forecastCalls = 0
    var failForecast = false

    fun fetchJson(url: String): JsonElement {
        if (url.startsWith("https://geocoding-api.open-meteo.com/")) {
            val rawName = URLDecoder.decode(url.substringAfter("name=").substringBefore("&"), "UTF-8")
            val key = rawName.trim().lowercase(Locale("ru", "RU"))
            val place = places[key]
            return buildJsonObject {
                if (place != null) {
                    put("results", buildJsonArray {
                        add(buildJsonObject {
                            put("name", place.name)
                            put("latitude", place.latitude)
                            put("longitude", place.longitude)
                            place.country?.let { put("country", it) }
                            place.admin1?.let { put("admin1", it) }
                        })
                    })
                } else {
                    put("results", buildJsonArray { })
                }
            }
        }
        forecastCalls++
        if (failForecast) throw IllegalStateException("offline")
        return forecastJson()
    }

    private fun forecastJson(): JsonObject {
        val dates = (0 until MAX_FORECAST_DAYS).map { today.plusDays(it.toLong()) }
        val current = buildJsonObject {
            put("time", "2026-12-14T14:00")
            put("temperature_2m", 5.2)
            put("relative_humidity_2m", 78.0)
            put("apparent_temperature", 2.4)
            put("is_day", 1)
            put("precipitation", 0.2)
            put("weather_code", 3)
            put("cloud_cover", 90.0)
            put("surface_pressure", 990.0)
            put("wind_speed_10m", 3.4)
            put("wind_direction_10m", 225.0)
        }
        val daily = buildJsonObject {
            put("time", buildJsonArray { dates.forEach { add(JsonPrimitive(it.toString())) } })
            put("weather_code", buildJsonArray {
                dates.indices.forEach { i -> add(JsonPrimitive(if (i == 2 || i == 4) 61 else if (i == 0) 3 else 1)) }
            })
            put("temperature_2m_max", buildJsonArray { dates.indices.forEach { i -> add(JsonPrimitive(7 - i)) } })
            put("temperature_2m_min", buildJsonArray { dates.indices.forEach { i -> add(JsonPrimitive(1 - i)) } })
            put("apparent_temperature_max", buildJsonArray { dates.indices.forEach { i -> add(JsonPrimitive(4 - i)) } })
            put("apparent_temperature_min", buildJsonArray { dates.indices.forEach { i -> add(JsonPrimitive(-2 - i)) } })
            put("sunrise", buildJsonArray { dates.forEach { add(JsonPrimitive("${it}T08:12")) } })
            put("sunset", buildJsonArray { dates.forEach { add(JsonPrimitive("${it}T16:40")) } })
            put("uv_index_max", buildJsonArray { dates.indices.forEach { add(JsonPrimitive(2.0)) } })
            put("precipitation_sum", buildJsonArray {
                dates.indices.forEach { i -> add(JsonPrimitive(if (i == 2) 1.2 else if (i == 4) 0.8 else 0.0)) }
            })
            put("precipitation_probability_max", buildJsonArray {
                dates.indices.forEach { i ->
                    add(JsonPrimitive(if (i == 0) 20 else if (i == 2 || i == 4) 70 else 10))
                }
            })
            put("wind_speed_10m_max", buildJsonArray { dates.indices.forEach { i -> add(JsonPrimitive(4 + (i % 3))) } })
            put("wind_gusts_10m_max", buildJsonArray { dates.indices.forEach { add(JsonPrimitive(9.0)) } })
            put("wind_direction_10m_dominant", buildJsonArray { dates.indices.forEach { add(JsonPrimitive(225.0)) } })
        }
        val hourly = buildJsonObject {
            val times = mutableListOf<String>()
            val temps = mutableListOf<Double>()
            val feels = mutableListOf<Double>()
            val precip = mutableListOf<Int>()
            val mm = mutableListOf<Double>()
            val codes = mutableListOf<Int>()
            val winds = mutableListOf<Double>()
            dates.forEachIndexed { dayIndex, date ->
                for (hour in 0..23) {
                    times += "${date}T${"%02d".format(hour)}:00"
                    when {
                        dayIndex == 1 && hour == 9 -> {
                            temps += -2.0; feels += -4.0; precip += 10; mm += 0.0; codes += 1; winds += 2.0
                        }
                        dayIndex == 0 && hour == 17 -> {
                            temps += 8.0; feels += 7.0; precip += 10; mm += 0.0; codes += 3; winds += 3.0
                        }
                        dayIndex == 0 && hour == 18 -> {
                            temps += 4.0; feels += 3.0; precip += 70; mm += 1.5; codes += 61; winds += 4.0
                        }
                        dayIndex == 0 && hour == 19 -> {
                            temps += 3.0; feels += 2.0; precip += 70; mm += 0.8; codes += 61; winds += 3.0
                        }
                        dayIndex == 0 && hour == 20 -> {
                            temps += 2.0; feels += 0.0; precip += 20; mm += 0.0; codes += 3; winds += 3.0
                        }
                        else -> {
                            temps += 5.0; feels += 2.0; precip += 10; mm += 0.0; codes += 3; winds += 3.0
                        }
                    }
                }
            }
            put("time", buildJsonArray { times.forEach { add(JsonPrimitive(it)) } })
            put("temperature_2m", buildJsonArray { temps.forEach { add(JsonPrimitive(it)) } })
            put("apparent_temperature", buildJsonArray { feels.forEach { add(JsonPrimitive(it)) } })
            put("precipitation_probability", buildJsonArray { precip.forEach { add(JsonPrimitive(it)) } })
            put("precipitation", buildJsonArray { mm.forEach { add(JsonPrimitive(it)) } })
            put("weather_code", buildJsonArray { codes.forEach { add(JsonPrimitive(it)) } })
            put("wind_speed_10m", buildJsonArray { winds.forEach { add(JsonPrimitive(it)) } })
        }
        return buildJsonObject {
            put("timezone", "Asia/Yekaterinburg")
            put("current", current)
            put("daily", daily)
            put("hourly", hourly)
        }
    }
}
