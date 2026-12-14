package dev.afina.modules.weather

import dev.afina.core.integrations.BuiltinModule
import dev.afina.core.integrations.ModuleFactory
import dev.afina.core.integrations.ModuleHost
import dev.afina.core.integrations.ModuleManifest
import dev.afina.core.integrations.ToolCallContext
import dev.afina.core.integrations.ToolCallResult
import dev.afina.core.integrations.ToolManifest
import dev.afina.core.integrations.stringArg
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId

class EntryPoint : ModuleFactory {
    override fun create(host: ModuleHost, manifest: ModuleManifest): BuiltinModule =
        WeatherModule(WeatherSkill(), manifest)
}

/** Current weather and multi-day forecast via Open-Meteo, exposed as one agent tool. */
internal class WeatherModule(
    private val weather: WeatherSkill,
    override val manifest: ModuleManifest,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : BuiltinModule {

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
        val today = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()

        val period = when {
            rawWhen.isNotBlank() -> WeatherPeriodParser.parse(rawWhen, today)
                ?: WeatherPeriodParser.parse(requestText, today)
                ?: return ToolCallResult.failure(
                    "invalid_args",
                    "Не понял срок «${rawWhen.take(80)}». Спросите про погоду сейчас, сегодня, завтра, " +
                        "послезавтра, в конкретный день, на выходные или на несколько дней (до 16).",
                )
            requestText.isNotBlank() -> WeatherPeriodParser.parse(requestText, today) ?: WeatherPeriod.Now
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
