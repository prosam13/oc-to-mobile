# Как собирать приложение

Проект ведётся в двух линиях, и обе должны собираться независимо.

| Линия | Ветка | Пакет | Для чего |
|---|---|---|---|
| Релиз | `main` | `com.spz.octomobile` | то, что уходит пользователям |
| Pro | `pro` | `com.spz.octomobile.pro` | слои A–C: управление приложениями, экран, снимки |

Разные applicationId нужны, чтобы обе сборки могли стоять на одном телефоне
одновременно и не затирать данные друг друга (пакет = каталог данных).

## Релизная линия

Релизная линия живёт в отдельной рабочей копии, чтобы правки pro не мешали
выпуску. Копия лежит внутри проекта, в игнорируемой папке `_work`:

```powershell
git worktree add _work\main main
```

Один раз после создания копии нужно подложить то, что не хранится в git:

```powershell
Copy-Item _signing\*.jks _work\main\_signing\ -Force
cmd /c mklink /J "_work\main\app\assets\runtime" "%CD%\app\assets\runtime"
```

`app\assets\runtime` — payload рантайма (~344 МБ), он не в git; junction
позволяет не копировать его целиком.

Сборка релиза:

```powershell
cd _work\main
python tools\build.py --release --with-runtime --version-code 77 --version-name 0.3.45
```

Результат — `_work\main\build\octomobile-release.apk`.

## Pro-линия

Основная рабочая копия проекта (там же, где вы читаете этот файл):

```powershell
python tools\build.py --with-runtime --version-code 91 --version-name 0.4.0-pro-dbg
```

Результат — `build\octomobile-pro-debug.apk`.

`--app-id` подменяет applicationId (по умолчанию `com.spz.octomobile`).
Манифест при этом переписывается: `package` меняется на новый id, а
относительные имена компонентов (`.MainActivity` и т.п.) раскрываются в
базовый пакет — Java-классы остаются в `com.spz.octomobile.*`. R.java
генерируется в базовом пакете через `--custom-package`, поэтому в Java-коде
всегда `com.spz.octomobile.R`, независимо от app id.

## Версии и установка

- `versionCode` растёт в обеих линиях независимо. Устанавливать сборку с
  меньшим кодом поверх большей можно только через `adb install -r -d`, и
  только пока приложение debuggable.
- Откат с pro на релиз: `adb install -r -d build\octomobile-release.apk`
  (данные не стираются).
- `am force-stop com.spz.octomobile.pro` на MIUI/HyperOS сбрасывает
  разрешение службы доступности — при проверках используйте `install -r`
  и `am start`.

## Слияние линий

Общих файлов немного: манифест, `MainActivity`, `WebBridge`, `UiText`,
`RuntimeService` и строки ресурсов; остальной код pro лежит отдельно в
`com.spz.octomobile.control.*`. Порядок такой: `main` → `pro` (подтягиваем
релизные правки), а когда pro готов к выпуску — `pro` → `main` и релиз
получает те же слои уже под основным пакетом.
