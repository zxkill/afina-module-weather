# AGENTS.md — afina-module-weather

Модуль погоды AFINA Core. Работает через Open-Meteo, без API-ключа и без
аккаунта. Владеет только инструментом `weather_now` и голосовыми триггерами.

## Что важно

- `manifest.json`: id `weather`, version `0.2.3`, `minServerVersion` `0.6.12`,
  entryPoint `dev.afina.modules.weather.EntryPoint`.
- Инструмент: `weather_now` (`{ "city": "..." }`). Триггеры: `weather.now`
  («погода», «прогноз», «температура», «осадки», «ветер»).
- `WeatherModule` реализует `BuiltinModule`; `WeatherSkill` делает HTTP-запрос к
  Open-Meteo и возвращает текст/данные. Локальный `WeatherSnapshot` — часть
  модуля, не ядра.
- Не возвращай `WeatherExtension` и не добавляй погодные города/фразы в ядро.
  Всё, что нужно ядру, — манифест и `ToolCallResult`.
- Сеть: только публичный HTTPS Open-Meteo; ключей и секретов нет.

## Документация

1. `README.md` этого репозитория.
2. `afina-core/docs/MODULE_CONTRACT.md` — полный контракт разработки модулей.
3. `afina-core/docs/INTEGRATIONS.md` — каталог, установка, подпись.
4. `afina-core/docs/CORE_INDEPENDENCE.md` — почему погода не в ядре.

## Сборка

```powershell
cd C:\Projects\AI_Jarvis\afina-core
# ядро должно быть собрано, чтобы был SDK-jar
cd source\android; .\gradlew.bat --no-daemon :app:assembleDebug; cd ..\..
.\source\android\gradlew.bat --no-daemon -p scripts/module-build `
  -PmoduleDir=..\afina-module-weather `
  -PcoreSdk=source\android\app\build\intermediates\compile_app_classes_jar\debug\bundleDebugClassesToCompileJar\classes.jar `
  -PbuildToolsVersion=37.0.0 moduleDex
```

DEX: `build/dex/classes.dex`.

## Подпись и релиз

```powershell
cd C:\Projects\AI_Jarvis\afina-core
$env:AFINA_MODULE_KEY_PASSWORD=(Get-Content ..\secrets\afina-module-signing-2026.password.txt -Raw).Trim()
python scripts/package_module.py ..\afina-module-weather --key ..\secrets\afina-module-signing-2026.pem
```

1. Подними `version` в `manifest.json` (патч для фиксов, минор для нового
   пользовательского функционала) и при необходимости `minServerVersion`.
2. Собери DEX и подпиши; проверь `build/release/manifest.json`.
3. Закоммить, поставь тег `v<version>`, запушь `main` и тег.
4. Создай GitHub Release с `manifest.json`, `manifest.sig`, `module.zip`.
5. Обнови `afina-core/modules/registry.json` (`version`, URL, `sha256`,
   `signature`) и запушь `main`. Для офлайн-каталога выпусти патч ядра.

## Проверка

- Установи модуль через каталог панели или
  `POST /v1/integrations/catalog/weather/install`.
- Текстом: `погода` → route `weather.now`, skill `weather`.
- Голосом: «Афина, какая сегодня погода?» (нужен рабочий ASR).
- Ожидаемый ответ: город, температура, ощущаемая, диапазон, осадки.
