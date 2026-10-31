# Скрипты сборки

Вспомогательные скрипты для тех, кто собирает приложение сам. Для обычной работы с приложением они не нужны — готовый APK лежит в [Releases](https://github.com/prosam13-ui/opencode_android/releases/latest).

| Скрипт | Что делает |
|---|---|
| `build.py` | Собирает APK без Gradle: `aapt2`, `javac`, `d8`, `zipalign`, `apksigner`. Флаги: `--release`, `--install`, `--with-runtime`, `--version-code`, `--version-name`. |
| `fetch_runtime.py` | Скачивает окружение, в котором работает opencode: Termux bootstrap, `proot` и библиотеки, готовый opencode. Результат кладётся в `app/assets/runtime/arm64-v8a/`. Нужен один раз перед первой сборкой с `--with-runtime`. |
| `fetch_assets.py` | Забирает веб-интерфейс opencode (`index.html` и `/_assets/*`) с работающего сервера в локальную папку — чтобы посмотреть разметку и тексты. |
| `fetch_webui.py` | То же самое, но с dev-сервера: складывает интерфейс в `_work/webui/` для поиска строк, которые потом правятся в приложении. |
| `make_icons.py` | Готовит иконки приложения под все плотности экрана из исходной картинки. |

Пример полной сборки:

```
python tools/fetch_runtime.py
python tools/build.py --release --with-runtime --version-code 58 --version-name 0.3.35
```

Требуется Python 3.10+, JDK 17 и Android SDK с `build-tools 34` и `platform 34`.
