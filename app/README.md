# App sources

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
