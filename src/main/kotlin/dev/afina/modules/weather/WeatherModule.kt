package dev.afina.modules.weather

import dev.afina.core.integrations.BuiltinModule
import dev.afina.core.integrations.ModuleFactory
import dev.afina.core.integrations.ModuleHost
import dev.afina.core.integrations.ModuleManifest
import dev.afina.core.integrations.ToolCallContext
import dev.afina.core.integrations.ToolCallResult
import dev.afina.core.integrations.ToolManifest
import dev.afina.core.integrations.WidgetContext
import dev.afina.core.integrations.WidgetModule
import dev.afina.core.integrations.WidgetPayload
import dev.afina.core.integrations.WidgetProvider
import dev.afina.core.integrations.stringArg
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId

class EntryPoint : ModuleFactory {
    override fun create(host: ModuleHost, manifest: ModuleManifest): BuiltinModule =
        WeatherModule(WeatherSkill(), manifest)
}

/** Current weather, hourly details and multi-day forecast via Open-Meteo. */
internal class WeatherModule(
    private val weather: WeatherSkill,
    override val manifest: ModuleManifest,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : BuiltinModule, WidgetModule {

    override suspend fun execute(context: ToolCallContext, tool: ToolManifest): ToolCallResult {
        if (tool.name != "weather.get" && tool.name != "weather_now") {
            return ToolCallResult.failure("unknown_tool", "Неизвестный инструмент погоды.")
        }
        val requestedCity = context.args.stringArg("city")?.trim().orEmpty()
        val city = requestedCity
            .ifBlank { context.settings?.stringArg("city")?.trim().orEmpty() }
            .ifBlank { DEFAULT_CITY }
        val rawWhen = context.args.stringArg("when")?.trim().orEmpty()
        val requestText = context.request?.content.orEmpty()
        val zone = zoneOf(context.request?.timezone)
        val nowDateTime = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDateTime()

        val period = when {
            rawWhen.isNotBlank() -> WeatherPeriodParser.parse(rawWhen, nowDateTime)
                ?: WeatherPeriodParser.parse(requestText, nowDateTime)
                ?: return ToolCallResult.failure(
                    "invalid_args",
                    "Не понял срок «${rawWhen.take(80)}». Спросите про погоду сейчас, сегодня, завтра, " +
                        "послезавтра, в конкретный день, на выходные, на несколько дней (до 16), " +
                        "по часам или в конкретное время.",
                )
            requestText.isNotBlank() ->
                WeatherPeriodParser.parse(requestText, nowDateTime) ?: WeatherPeriod.Now
            else -> WeatherPeriod.Now
        }

        return try {
            val report = weather.report(city, period, zone)
            ToolCallResult(
                ok = true,
                text = report.text,
                data = report.data,
                displayText = report.displayText,
                modelText = report.modelText,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: CityNotFoundException) {
            ToolCallResult.failure(
                "city_not_found",
                "Не нашёл город «${e.query.take(60)}». Проверьте название или укажите ближайший крупный город.",
            )
        } catch (e: WeatherPeriodException) {
            ToolCallResult.failure(
                e.code,
                e.message ?: "Не удалось построить прогноз на этот срок.",
            )
        } catch (e: Throwable) {
            ToolCallResult.failure(
                "module_error",
                "Не удалось получить погоду для «${city.take(60)}». Проверьте интернет на телефоне и попробуйте ещё раз.",
            )
        }
    }

    override fun widgetProvider(widgetId: String): WidgetProvider? = when (widgetId) {
        "weather.current" -> WidgetProvider { context -> renderWidget(context, "current") }
        "weather.tomorrow" -> WidgetProvider { context -> renderWidget(context, "tomorrow") }
        "weather.hourly" -> WidgetProvider { context -> renderWidget(context, "hourly") }
        else -> null
    }

    private suspend fun renderWidget(context: WidgetContext, kind: String): WidgetPayload {
        val city = context.settings.stringArg("city")?.trim().orEmpty()
            .ifBlank { context.moduleSettings.stringArg("city")?.trim().orEmpty() }
            .ifBlank { DEFAULT_CITY }
        return try {
            val data = weather.widgetData(city, if (kind == "hourly") 12 else 8, ZoneId.systemDefault())
            when (kind) {
                "current" -> WeatherReportBuilder.buildCurrentWidget(data, city)
                "tomorrow" -> WeatherReportBuilder.buildTomorrowWidget(data, city)
                else -> WeatherReportBuilder.buildHourlyWidget(data, city)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: CityNotFoundException) {
            WidgetPayload.Error("Не нашёл город «${e.query.take(40)}». Проверьте настройки виджета.")
        } catch (e: Throwable) {
            WidgetPayload.Error("Не удалось получить погоду. Проверьте интернет.")
        }
    }

    override suspend fun health(): ToolCallResult = try {
        weather.report(DEFAULT_CITY, WeatherPeriod.Now, zoneOf(null))
        ToolCallResult(true, "Open-Meteo доступен")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        ToolCallResult(
            false,
            "Open-Meteo недоступен: ${(e.message ?: e.javaClass.simpleName).take(120)}",
            errorCode = "module_error",
        )
    }

    private fun zoneOf(raw: String?): ZoneId =
        raw?.takeIf { it.isNotBlank() }?.let { runCatching { ZoneId.of(it) }.getOrNull() }
            ?: ZoneId.systemDefault()
}
