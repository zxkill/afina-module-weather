package dev.afina.modules.weather

import dev.afina.core.integrations.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class EntryPoint : ModuleFactory {
    override fun create(host: ModuleHost, manifest: ModuleManifest): BuiltinModule = WeatherModule(WeatherSkill(), manifest)
}

/** Weather via the existing Open-Meteo provider, exposed as a module tool. */
internal class WeatherModule(
    private val weather: WeatherSkill,
    override val manifest: ModuleManifest,
) : BuiltinModule, WeatherExtension {
    override suspend fun snapshot(city: String): WeatherSnapshot = weather.snapshot(city)

    override suspend fun execute(context: ToolCallContext, tool: ToolManifest): ToolCallResult {
        if (tool.name != "weather_now") {
            return ToolCallResult.failure("unknown_tool", "Неизвестный инструмент погоды.")
        }
        val requested = context.args.stringArg("city")?.trim().orEmpty()
        val city = requested.ifBlank { "Магнитогорск" }
        return try {
            val snapshot = weather.snapshot(city)
            ToolCallResult(
                true,
                snapshot.text,
                buildJsonObject {
                    put("city", snapshot.city)
                    put("source", "open-meteo")
                    put("temperature", snapshot.temperature)
                    put("feelsLike", snapshot.feelsLike)
                    put("minToday", snapshot.minToday)
                    put("maxToday", snapshot.maxToday)
                    put("precipitationChance", snapshot.precipitationChance)
                    put("updatedAt", snapshot.updatedAt)
                    put("latitude", snapshot.latitude)
                    put("longitude", snapshot.longitude)
                },
            )
        } catch (e: Throwable) {
            ToolCallResult.failure(
                "module_error",
                "Не удалось получить погоду для «$city». Проверьте интернет на телефоне и попробуйте ещё раз.",
            )
        }
    }

    override suspend fun health(): ToolCallResult = try {
        weather.snapshot("Магнитогорск")
        ToolCallResult(true, "Open-Meteo доступен")
    } catch (e: Throwable) {
        ToolCallResult(false, "Open-Meteo недоступен: ${(e.message ?: e.javaClass.simpleName).take(120)}", errorCode = "module_error")
    }
}
