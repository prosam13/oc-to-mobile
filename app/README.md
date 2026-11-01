# App sources / Исходники приложения

**[Русский](#русский) · [English](#english)**

---

## Русский

Что где лежит в `app/`.

| Путь | Содержимое |
|---|---|
| `AndroidManifest.xml` | Активности, foreground-сервис, приёмник уведомлений о разрешениях |
| `java/com/spz/octomobile/` | Хост WebView, JS-мост (`OCMobile`), уведомления, профили серверов, правки перевода |
| `java/com/spz/octomobile/runtime/` | Распаковка рантайма, процесс сервера, выбор порта, поток событий, обновления |
| `java/com/spz/octomobile/ui/` | Выбор папки |
| `assets/servers.html` | Стартовый экран: профили серверов, подключение, сканирование QR |
| `assets/autoconnect.js`, `projectpick.js`, `projects_seed.js` | Внедряются в веб-интерфейс opencode |
| `assets/notifyshim.js` | Веб-уведомления → уведомления Android |
| `assets/i18n_ru_patch.json`, `i18n_ru_override.json` | Патч русского перевода и принудительные переопределения |
| `res/` | Разметка, иконки, строки, стили |

---

## English

What lives where in `app/`.

| Path | Contents |
|---|---|
| `AndroidManifest.xml` | Activities, foreground service, notification permission receiver |
| `java/com/spz/octomobile/` | WebView host, JS bridge (`OCMobile`), notifications, server profiles, i18n patches |
| `java/com/spz/octomobile/runtime/` | Runtime unpacking, server process, port allocation, event stream, updates |
| `java/com/spz/octomobile/ui/` | Folder picker |
| `assets/servers.html` | Start screen: server profiles, connecting, QR scan |
| `assets/autoconnect.js`, `projectpick.js`, `projects_seed.js` | Injected into the opencode web UI |
| `assets/notifyshim.js` | Web Notification API → Android notifications |
| `assets/i18n_ru_patch.json`, `i18n_ru_override.json` | Russian translation patch and forced overrides |
| `res/` | Layouts, icons, strings, styles |
