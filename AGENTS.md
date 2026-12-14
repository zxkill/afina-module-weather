# AGENTS.md — afina-module-weather

Модуль погоды AFINA Core. Работает через Open-Meteo, без API-ключа и без
аккаунта. Владеет инструментом `weather.get`, настройкой города по умолчанию,
виджетами и голосовыми триггерами.

## Что важно

- `manifest.json`: id `weather`, version `0.4.0`, `minServerVersion` `0.7.21`
  (нужны `match: "exact"`/`params` у триггеров и перенос ранее добавленных
  manifest-виджетов на provider), entryPoint
  `dev.afina.modules.weather.EntryPoint`.
- Инструмент: `weather.get` (`city` и `when` — оба необязательны). `city`
  берётся из аргумента, иначе из `context.settings.city`, иначе
  «Магнитогорск». `when` — человеческий срок: сейчас/сегодня/завтра/
  послезавтра, день недели, дата, «на выходные», «на неделю», «на следующую
  неделю», «на N дней», «через N дней», «утром/днём/вечером/ночью»,
  «через N часов», «сегодня в 18:00», «по часам», «на ближайшие N часов»,
  «будет ли дождь в ближайшие N часов», «когда дождь закончится/начнётся»,
  «когда потеплеет/похолодает». Максимум 16 дней (forecast_days Open-Meteo);
  длинные диапазоны обрезаются с пояснением, дата дальше 16 дней — ошибка
  `out_of_range`.
- `WeatherModule` реализует `BuiltinModule` и `WidgetModule`; `WeatherSkill` ходит в
  Open-Meteo (geocoding + forecast, кэш 10 минут, fallback на прошлый ответ
  при сбое сети); `WeatherModels.kt` — разбор срока и модели данных;
  `WeatherReportBuilder.kt` собирает `text`/`displayText`/`modelText`/`data`.
  `data` сохраняет старые поля (`city`, `temperature`, `feelsLike`,
  `minToday`, `maxToday`, `precipitationChance`, `updatedAt`, `latitude`,
  `longitude`) и добавляет `current`, `days`, `when`, `period`, `timezone`.
- `text` — короткая фраза для озвучки; для прогноза на 3+ дня это сводка, а
  список дней — в `displayText`. `modelText` содержит все выбранные дни,
  чтобы агент мог ответить по данным инструмента.
- Триггеры только в манифесте, все с `match: "exact"` и `params.when`.
  Простые фразы без города/уточнений перехватываются локально; свободные
  вопросы («какая погода в Москве в пятницу», «какая погода в Москве в 18:00»,
  «нужна ли куртка завтра») должны уходить агенту и вызывать `weather.get`.
  Фразы не дублировать между триггерами.
- Виджеты `weather.current`, `weather.tomorrow`, `weather.hourly` — provider-
  виджеты (крупная температура, ощущения, осадки, ближайшие часы). Старые
  manifest-виджеты с теми же id должны продолжать работать: для этого ядро
  0.7.21+ принимает provider-запись для ранее добавленного manifest-виджета.
- Не возвращай `WeatherExtension` и не добавляй погодные города/фразы в ядро.
  Всё, что нужно ядру, — манифест и `ToolCallResult`.
- Сеть: только публичный HTTPS Open-Meteo; ключей и секретов нет.
- `tool.name == "weather_now"` поддерживается в `execute` как алиас старого
  имени, но в манифесте публикуется только `weather.get`.

## Документация

1. `README.md` этого репозитория.
2. `afina-core/docs/MODULE_CONTRACT.md` — полный контракт разработки модулей.
3. `afina-core/docs/INTEGRATIONS.md` — каталог, установка, подпись.
4. `afina-core/docs/CORE_INDEPENDENCE.md` — почему погода не в ядре.

## Сборка и тесты

```powershell
cd C:\Projects\AI_Jarvis\afina-core
# ядро должно быть собрано, чтобы был SDK-jar
cd source\android; .\gradlew.bat --no-daemon :app:assembleDebug; cd ..\..
# тесты модуля (parser, формат, кэш, манифест, маршрутизация exact-триггеров)
.\source\android\gradlew.bat --no-daemon -p scripts/module-build `
  -PmoduleDir=..\afina-module-weather `
  -PcoreSdk=source\android\app\build\intermediates\compile_app_classes_jar\debug\bundleDebugClassesToCompileJar\classes.jar `
  -PbuildToolsVersion=37.0.0 test
# DEX
.\source\android\gradlew.bat --no-daemon -p scripts/module-build `
  -PmoduleDir=..\afina-module-weather `
  -PcoreSdk=source\android\app\build\intermediates\compile_app_classes_jar\debug\bundleDebugClassesToCompileJar\classes.jar `
  -PbuildToolsVersion=37.0.0 moduleDex
```

DEX: `build/dex/classes.dex`. Тесты используют фейковый транспорт, в реальный
Open-Meteo не ходят.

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
- Текстом: `погода на завтра` → route `weather.tomorrow`, ответ «Завтра в …»;
  `прогноз на неделю` → сводка в `text`, список дней в `displayText`.
- Свободная форма через агента: «Какая погода в Москве в пятницу?» →
  инструмент `weather_get` с `city=Москва`, `when=в пятницу`.
- Голосом: «Афина, какая сегодня погода?» (нужен рабочий ASR).
- Ожидаемый ответ: город, температура, ощущаемая, диапазон, осадки; для
  нескольких дней — сводка голосом и список на экране.
